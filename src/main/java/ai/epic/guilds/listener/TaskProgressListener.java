package ai.epic.guilds.listener;

import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.service.BuffService;
import ai.epic.guilds.service.GuildService;
import io.papermc.paper.event.entity.EntityCompostItemEvent;
import io.papermc.paper.event.player.PlayerTradeEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.Biome;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.CauldronLevelChangeEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.entity.EntityTameEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceExtractEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerEggThrowEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.raid.RaidFinishEvent;
import org.bukkit.event.raid.RaidTriggerEvent;
import org.bukkit.inventory.BrewerInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;
import org.bukkit.projectiles.ProjectileSource;

/**
 * Turns Paper gameplay events into Guild Assignment progress and applies the
 * event-driven Passive Perks and Boosts that change those actions.
 *
 * <p>Each handler reads one kind of player action (breaking, placing, fishing,
 * crafting, smelting, brewing, breeding, combat, travel, enchanting, eating and
 * similar) and reports it through {@link GuildService#recordProgress}; which
 * tasks exist and what they award stay in {@code GuildService}. Perk effects
 * such as Timber felling, crop replanting, relic mining and stamina relief take
 * their strength from {@link BuffService#eventPerkValue} and
 * {@link BuffService#hasEventPerk}.
 *
 * <p>All state is in memory and is lost on restart. Per-player session state
 * (the Timber re-entry guard, recent block work, recent combat and fall damage,
 * woodland camouflage refresh) is cleared on join, and on quit only when
 * {@link GuildService#forgetPlayer} says that quit owns the cleanup. A
 * placed-block ledger keyed by world position stops players earning break
 * progress from blocks they placed, and awards place progress only after a
 * block has stood for {@code PLACED_BLOCK_TASK_MATURITY_TICKS} (five minutes),
 * checked by a sweep every 30 seconds; it holds at most
 * {@code MAX_TRACKED_PLACED_BLOCKS} entries for up to seven days. Brewed potion
 * slots belong to their brewing stand until a player takes them.
 *
 * <p>Runs on the server main thread: handlers are Bukkit events and the
 * constructor schedules the maturity sweep for the plugin's lifetime. Trees,
 * leaf canopies and wooded biomes are recognised by material and biome name, so
 * a new Minecraft wood type must be added to {@code TIMBER_LOGS} and
 * {@code TIMBER_CANOPY_BLOCKS}.
 */
public final class TaskProgressListener implements Listener {
    private static final String ALCHEMICAL_TOLERANCE_PERK = "alchemical_tolerance";
    private static final String ANIMAL_BOND_PERK = "animal_bond";
    private static final String ADVENTURING_STAMINA_PERK = "adventuring_stamina";
    private static final String BLAST_PADDING_PERK = "blast_padding";
    private static final String BUILDING_STAMINA_PERK = "building_stamina";
    private static final String CAVE_HARDENED_PERK = "cave_hardened";
    private static final String CROP_RENEWAL_PERK = "crop_renewal";
    private static final String CULINARY_MAGIC_PERK = "culinary_magic";
    private static final String ENCHANTING_XP_REFUND_PERK = "enchanting_xp_refund";
    private static final String ENGINEERING_STAMINA_PERK = "engineering_stamina";
    private static final String HARVEST_BOUNTY_PERK = "harvest_bounty";
    private static final String FARMING_STAMINA_PERK = "farming_stamina";
    private static final String LOGGING_STAMINA_PERK = "logging_stamina";
    private static final String MINING_STAMINA_PERK = "mining_stamina";
    private static final String MINER_RELIC_MINING_PERK = "relic_mining";
    private static final String MOUNT_ENDURANCE_PERK = "mount_endurance";
    private static final String OCEAN_VETERAN_PERK = "ocean_veteran";
    private static final String POTION_MASTERY_PERK = "potion_mastery";
    private static final String PRECISION_DISASSEMBLY_PERK = "precision_disassembly";
    private static final String REDUCE_FALL_DAMAGE_PERK = "reduce_fall_damage";
    private static final String SCAFFOLD_SAFETY_PERK = "scaffold_safety";
    private static final String SCHOLARLY_WARD_PERK = "scholarly_ward";
    private static final String SWIMMING_STAMINA_PERK = "swimming_stamina";
    private static final String SURVIVOR_INSTINCT_PERK = "survivor_instinct";
    private static final String TIMBER_HARVEST_PERK = "timber_harvest";
    private static final String WELL_FED_PERK = "well_fed";
    private static final String WOODLAND_CAMOUFLAGE_PERK = "woodland_camouflage";
    private static final String WOODLAND_FOOTING_PERK = "woodland_footing";
    private static final int TIMBER_HARVEST_HARD_LIMIT = 64;
    private static final int TIMBER_HARVEST_HORIZONTAL_RADIUS = 8;
    private static final int TIMBER_HARVEST_VERTICAL_RADIUS = 32;
    private static final long BLOCK_WORK_CONTEXT_TTL_MILLIS = 10_000L;
    private static final long DAMAGE_CONTEXT_TTL_MILLIS = 2_000L;
    static final long PLACED_BLOCK_TASK_MATURITY_TICKS = 20L * 60L * 5L;
    private static final long PLACED_BLOCK_MATURITY_SWEEP_TICKS = 20L * 30L;
    static final long PLACED_BLOCK_LEDGER_RETENTION_MILLIS = 1000L * 60L * 60L * 24L * 7L;
    static final int MAX_TRACKED_PLACED_BLOCKS = 25_000;
    private static final int ANIMAL_BOND_RADIUS_BLOCKS = 16;
    private static final int WELL_FED_DURATION_TICKS = 8 * 20;
    private static final long WOODLAND_CAMOUFLAGE_REFRESH_MILLIS = 10_000L;
    private static final int EXPERIENCE_BOTTLE_AVERAGE_XP = 7;
    private static final NamespacedKey CHEF_FOOD_EFFECT_KEY = new NamespacedKey("epicai-guilds", "chef_food_effect");
    private static final List<String> CHEF_FOOD_EFFECTS = List.of("speed", "haste", "regeneration", "resistance", "absorption");
    private static final Set<EntityType> OCEAN_HOSTILE_MOBS = Set.of(
            EntityType.DROWNED,
            EntityType.GUARDIAN,
            EntityType.ELDER_GUARDIAN
    );
    private static final Set<EntityType> RIDEABLE_ANIMALS = Set.of(
            EntityType.CAMEL,
            EntityType.DONKEY,
            EntityType.HAPPY_GHAST,
            EntityType.HORSE,
            EntityType.LLAMA,
            EntityType.MULE,
            EntityType.PIG,
            EntityType.SKELETON_HORSE,
            EntityType.STRIDER,
            EntityType.TRADER_LLAMA,
            EntityType.ZOMBIE_HORSE
    );
    private static final Set<EntityType> MILKABLE_ANIMALS = Set.of(
            EntityType.COW,
            EntityType.GOAT,
            EntityType.MOOSHROOM
    );
    private static final Set<EntityType> BOSS_TASK_MOBS = Set.of(
            EntityType.ELDER_GUARDIAN,
            EntityType.ENDER_DRAGON,
            EntityType.WARDEN,
            EntityType.WITHER
    );
    private static final Set<Material> FISHING_TREASURE = Set.of(
            Material.BOW,
            Material.ENCHANTED_BOOK,
            Material.FISHING_ROD,
            Material.NAUTILUS_SHELL,
            Material.SADDLE
    );
    private static final Set<Material> FISHING_JUNK = Set.of(
            Material.BOWL,
            Material.BAMBOO,
            Material.INK_SAC,
            Material.LEATHER,
            Material.LEATHER_BOOTS,
            Material.LILY_PAD,
            Material.ROTTEN_FLESH,
            Material.STICK,
            Material.STRING,
            Material.TRIPWIRE_HOOK,
            Material.POTION
    );
    private static final Set<Material> PREPARED_FOODS = Set.of(
            Material.BAKED_POTATO,
            Material.BEETROOT_SOUP,
            Material.BREAD,
            Material.CAKE,
            Material.COOKED_BEEF,
            Material.COOKED_CHICKEN,
            Material.COOKED_COD,
            Material.COOKED_MUTTON,
            Material.COOKED_PORKCHOP,
            Material.COOKED_RABBIT,
            Material.COOKED_SALMON,
            Material.COOKIE,
            Material.GOLDEN_CARROT,
            Material.MUSHROOM_STEW,
            Material.PUMPKIN_PIE,
            Material.RABBIT_STEW
    );
    private static final Set<Material> CHEF_ENCHANTABLE_FOODS = Set.of(
            Material.BAKED_POTATO,
            Material.BEETROOT_SOUP,
            Material.BREAD,
            Material.COOKED_BEEF,
            Material.COOKED_CHICKEN,
            Material.COOKED_COD,
            Material.COOKED_MUTTON,
            Material.COOKED_PORKCHOP,
            Material.COOKED_RABBIT,
            Material.COOKED_SALMON,
            Material.COOKIE,
            Material.GOLDEN_CARROT,
            Material.MUSHROOM_STEW,
            Material.PUMPKIN_PIE,
            Material.RABBIT_STEW
    );
    private static final Set<Material> MINER_RELIC_BLOCKS = Set.of(
            Material.BEDROCK,
            Material.BUDDING_AMETHYST,
            Material.END_PORTAL_FRAME,
            Material.REINFORCED_DEEPSLATE
    );
    private static final Set<Material> MINER_CUSTOM_BREAK_BLOCKS = Set.of(
            Material.BEDROCK,
            Material.END_PORTAL_FRAME
    );
    private static final Set<Material> MINER_NO_DROP_RELIC_BLOCKS = Set.of(
            Material.BEDROCK
    );
    private static final Set<String> TIMBER_LOGS = Set.of(
            "OAK_LOG",
            "SPRUCE_LOG",
            "BIRCH_LOG",
            "JUNGLE_LOG",
            "ACACIA_LOG",
            "DARK_OAK_LOG",
            "MANGROVE_LOG",
            "CHERRY_LOG",
            "PALE_OAK_LOG",
            "POPLAR_LOG",
            "CRIMSON_STEM",
            "WARPED_STEM"
    );
    private static final Set<String> TIMBER_CANOPY_BLOCKS = Set.of(
            "OAK_LEAVES",
            "SPRUCE_LEAVES",
            "BIRCH_LEAVES",
            "JUNGLE_LEAVES",
            "ACACIA_LEAVES",
            "DARK_OAK_LEAVES",
            "MANGROVE_LEAVES",
            "CHERRY_LEAVES",
            "PALE_OAK_LEAVES",
            "ORANGE_POPLAR_LEAVES",
            "RED_POPLAR_LEAVES",
            "YELLOW_POPLAR_LEAVES",
            "AZALEA_LEAVES",
            "FLOWERING_AZALEA_LEAVES",
            "NETHER_WART_BLOCK",
            "WARPED_WART_BLOCK"
    );

    private final GuildService guildService;
    private final BuffService buffService;
    private final Random random = new Random();
    private final Set<UUID> timberHarvesting = new HashSet<>();
    private final Map<UUID, BlockWorkContext> recentBlockWork = new HashMap<>();
    // Bukkit events and the maturity sweep both run on the main server thread.
    private final Map<BlockPosition, PlacedBlockRecord> placedBlocks = new LinkedHashMap<>();
    private final Map<UUID, Long> recentCombatDamage = new HashMap<>();
    private final Map<UUID, Long> recentFallDamage = new HashMap<>();
    private final Map<UUID, Long> woodlandCamouflageRefresh = new HashMap<>();
    private final Map<String, Set<Integer>> brewedPotionSlots = new HashMap<>();

    public TaskProgressListener(JavaPlugin plugin, GuildService guildService, BuffService buffService) {
        this.guildService = guildService;
        this.buffService = buffService;
        Bukkit.getScheduler().runTaskTimer(plugin, this::confirmMaturePlacedBlockProgress, PLACED_BLOCK_MATURITY_SWEEP_TICKS, PLACED_BLOCK_MATURITY_SWEEP_TICKS);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        clearPlayerSessionState(event.getPlayer().getUniqueId());
        guildService.warmPlayerAfterJoin(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (!guildService.forgetPlayer(event.getPlayer())) {
            return;
        }
        clearPlayerSessionState(event.getPlayer().getUniqueId());
    }

    private void clearPlayerSessionState(UUID playerId) {
        // Placed blocks belong to the block lifecycle, not a connection, and
        // brewed slots belong to a brewing stand until a player takes them.
        clearPlayerSessionState(
                playerId,
                timberHarvesting,
                List.of(
                        recentBlockWork,
                        recentCombatDamage,
                        recentFallDamage,
                        woodlandCamouflageRefresh
                )
        );
    }

    static void clearPlayerSessionState(
            UUID playerId,
            Set<UUID> sessionSet,
            List<? extends Map<UUID, ?>> sessionMaps
    ) {
        sessionSet.remove(playerId);
        sessionMaps.forEach(sessionMap -> sessionMap.remove(playerId));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockDamage(BlockDamageEvent event) {
        rememberBlockWork(event.getPlayer(), event.getBlock(), event.getItemInHand().getType());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        rememberBlockWork(event.getPlayer(), block, event.getPlayer().getInventory().getItemInMainHand().getType());
        boolean playerPlaced = removePlacedBlock(block);
        if (block.getBlockData() instanceof Ageable ageable && ageable.getAge() >= ageable.getMaximumAge()) {
            guildService.recordProgress(event.getPlayer(), TaskType.HARVEST_CROP, block.getType(), null, 1);
            scheduleCropRenewal(event.getPlayer(), block, block.getType());
        } else if (playerPlaced) {
            return;
        } else {
            guildService.recordProgress(event.getPlayer(), TaskType.BREAK_BLOCK, block.getType(), null, 1);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGuildWorkExhaustion(EntityExhaustionEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        double reduction = guildExhaustionReduction(player, event.getExhaustionReason());
        if (reduction <= 0D) {
            return;
        }
        event.setExhaustion((float) (event.getExhaustion() * Math.max(0D, 1D - Math.min(1D, reduction))));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEngineerRedstoneToolDamage(PlayerItemDamageEvent event) {
        if (!shouldCancelEngineerRedstoneToolDamage(
                event.getPlayer(),
                event.getItem().getType(),
                recentBlockWork.get(event.getPlayer().getUniqueId()),
                System.currentTimeMillis(),
                buffService.hasEventPerk(event.getPlayer(), PRECISION_DISASSEMBLY_PERK))) {
            return;
        }
        event.setCancelled(true);
        recentBlockWork.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHarvestBounty(BlockBreakEvent event) {
        if (event.getPlayer().getGameMode() == GameMode.CREATIVE) {
            return;
        }
        Block block = event.getBlock();
        Material bonus = harvestBountyDrop(block.getType(), block.getBlockData());
        if (bonus == null) {
            return;
        }
        double chance = buffService.eventPerkValue(event.getPlayer(), HARVEST_BOUNTY_PERK);
        if (chance <= 0D || random.nextDouble() >= Math.min(1D, chance)) {
            return;
        }
        block.getWorld().dropItemNaturally(block.getLocation().add(0.5D, 0.5D, 0.5D), new ItemStack(bonus, 1));
    }

    private void scheduleCropRenewal(Player player, Block block, Material crop) {
        if (!buffService.hasEventPerk(player, CROP_RENEWAL_PERK)) {
            return;
        }
        Material seed = cropRenewalSeed(crop);
        if (seed == null) {
            return;
        }
        Location location = block.getLocation();
        guildService.mainThreadHandoff().nextTurn(() -> replantCrop(player, location, crop, seed));
    }

    private void replantCrop(Player player, Location location, Material crop, Material seed) {
        Block block = location.getBlock();
        if (!block.getType().isAir() || !removeOneInventoryItem(player, seed)) {
            return;
        }
        block.setType(crop, true);
        BlockData blockData = block.getBlockData();
        if (blockData instanceof Ageable ageable) {
            ageable.setAge(0);
            block.setBlockData(ageable, true);
        }
    }

    private boolean removeOneInventoryItem(Player player, Material material) {
        ItemStack[] contents = player.getInventory().getStorageContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (item == null || item.getType() != material || item.getAmount() <= 0) {
                continue;
            }
            if (item.getAmount() == 1) {
                contents[slot] = null;
            } else {
                item.setAmount(item.getAmount() - 1);
                contents[slot] = item;
            }
            player.getInventory().setStorageContents(contents);
            return true;
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTimberHarvest(BlockBreakEvent event) {
        Player player = event.getPlayer();
        UUID playerId = player.getUniqueId();
        if (timberHarvesting.contains(playerId)
                || player.isSneaking()
                || player.getGameMode() == GameMode.CREATIVE
                || !isTreeLog(event.getBlock().getType())
                || !isAxe(player.getInventory().getItemInMainHand().getType())) {
            return;
        }

        int limit = timberHarvestLimit(buffService.eventPerkValue(player, TIMBER_HARVEST_PERK));
        if (limit <= 1) {
            return;
        }

        List<Block> treeLogs = collectConnectedTreeLogs(event.getBlock(), limit);
        if (treeLogs.size() <= 1 || !hasNaturalTreeCanopy(treeLogs)) {
            return;
        }

        treeLogs.removeIf(block -> sameBlock(block, event.getBlock()));
        treeLogs.sort(Comparator.comparingInt(Block::getY).reversed());

        timberHarvesting.add(playerId);
        try {
            for (Block log : treeLogs) {
                if (!isTreeLog(log.getType()) || !isAxe(player.getInventory().getItemInMainHand().getType())) {
                    break;
                }
                player.breakBlock(log);
            }
        } finally {
            timberHarvesting.remove(playerId);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMinerRelicBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (MINER_CUSTOM_BREAK_BLOCKS.contains(block.getType()) || !canMineRelicBlock(event.getPlayer(), block.getType())) {
            return;
        }
        event.setDropItems(false);
        event.setExpToDrop(0);
        if (dropsMinerRelicBlock(block.getType())) {
            block.getWorld().dropItemNaturally(block.getLocation().add(0.5D, 0.5D, 0.5D), new ItemStack(block.getType(), 1));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        trackPlacedBlock(event.getPlayer(), event.getBlockPlaced());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFertilize(BlockFertilizeEvent event) {
        if (event.getPlayer() == null) {
            return;
        }
        guildService.recordProgress(event.getPlayer(), TaskType.USE_BONE_MEAL, event.getBlock().getType(), null, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() == PlayerFishEvent.State.FISHING) {
            guildService.recordProgress(event.getPlayer(), TaskType.USE_FISHING_ROD_HOOK, Material.FISHING_ROD, null, 1);
            return;
        }
        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH || !(event.getCaught() instanceof Item item)) {
            return;
        }
        Material caught = item.getItemStack().getType();
        int amount = item.getItemStack().getAmount();
        guildService.recordProgress(event.getPlayer(), TaskType.CATCH_FISH, caught, null, amount);
        if (isFishingTreasure(caught)) {
            guildService.recordProgress(event.getPlayer(), TaskType.CATCH_TREASURE, caught, null, amount);
        } else if (isFishingJunk(caught)) {
            guildService.recordProgress(event.getPlayer(), TaskType.CATCH_JUNK, caught, null, amount);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCraftedChefFood(CraftItemEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || event.isShiftClick()) {
            return;
        }
        ItemStack result = event.getInventory().getResult();
        double chance = buffService.eventPerkValue(player, CULINARY_MAGIC_PERK);
        if (!isChefEnchantableFood(result) || chance <= 0D || random.nextDouble() >= Math.min(1D, chance)) {
            return;
        }
        ItemStack enchanted = enchantedChefFood(result, randomChefFoodEffect());
        event.getInventory().setResult(enchanted);
        event.setCurrentItem(enchanted);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCraft(CraftItemEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        ItemStack result = event.getRecipe().getResult();
        int craftedAmount = craftedTaskAmount(
                event.getAction(),
                result,
                event.getInventory().getMatrix(),
                player.getInventory().getStorageContents()
        );
        if (craftedAmount <= 0) {
            return;
        }
        guildService.recordProgress(player, TaskType.CRAFT_ITEM, result.getType(), null, craftedAmount);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFurnaceExtract(FurnaceExtractEvent event) {
        guildService.recordProgress(event.getPlayer(), TaskType.SMELT_ITEM, event.getItemType(), null, event.getItemAmount());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerTrade(PlayerTradeEvent event) {
        ItemStack result = event.getTrade().getResult();
        if (result.getType() == Material.AIR) {
            return;
        }
        guildService.recordProgress(event.getPlayer(), TaskType.TRADE_VILLAGER, result.getType(), null, result.getAmount());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemMend(PlayerItemMendEvent event) {
        guildService.recordProgress(event.getPlayer(), TaskType.REPAIR_ITEM, event.getItem().getType(), null, Math.max(1, event.getRepairAmount()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityCompost(EntityCompostItemEvent event) {
        if (event.getEntity() instanceof Player player) {
            guildService.recordProgress(player, TaskType.COMPOST_ITEM, event.getItem().getType(), null, 1);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChefFoodExtract(FurnaceExtractEvent event) {
        double chance = buffService.eventPerkValue(event.getPlayer(), CULINARY_MAGIC_PERK);
        if (!isChefEnchantableFood(event.getItemType()) || chance <= 0D || random.nextDouble() >= Math.min(1D, chance)) {
            return;
        }
        String effect = randomChefFoodEffect();
        guildService.mainThreadHandoff().nextTurn(() ->
                replacePlainFoodWithEnchanted(event.getPlayer(), event.getItemType(), effect));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBrew(BrewEvent event) {
        Set<Integer> slots = new HashSet<>();
        List<ItemStack> results = event.getResults();
        for (int slot = 0; slot < Math.min(3, results.size()); slot++) {
            if (isPotion(results.get(slot))) {
                slots.add(slot);
            }
        }
        String key = blockKey(event.getBlock());
        if (slots.isEmpty()) {
            brewedPotionSlots.remove(key);
        } else {
            brewedPotionSlots.put(key, slots);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBrewedPotionTake(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)
                || !(event.getView().getTopInventory() instanceof BrewerInventory brewerInventory)
                || !isBrewResultSlot(event.getRawSlot())
                || !removesBrewingResult(event.getAction())
                || !isPotion(event.getCurrentItem())) {
            return;
        }
        String key = brewingStandKey(brewerInventory);
        if (key == null) {
            return;
        }
        Set<Integer> eligibleSlots = brewedPotionSlots.get(key);
        if (eligibleSlots == null || !eligibleSlots.remove(event.getRawSlot())) {
            return;
        }
        if (eligibleSlots.isEmpty()) {
            brewedPotionSlots.remove(key);
        }
        ItemStack brewedPotion = event.getCurrentItem();
        guildService.recordProgress(
                player,
                TaskType.BREW_POTION,
                brewedPotion.getType(),
                null,
                potionType(brewedPotion),
                brewedPotion.getAmount()
        );
        double chance = buffService.eventPerkValue(player, POTION_MASTERY_PERK);
        if (chance <= 0D || random.nextDouble() >= Math.min(1D, chance)) {
            return;
        }
        ItemStack bonus = event.getCurrentItem().clone();
        bonus.setAmount(1);
        giveOrDrop(player, bonus);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBrewingStandMoveItem(InventoryMoveItemEvent event) {
        if (event.getSource() instanceof BrewerInventory brewerInventory) {
            String key = brewingStandKey(brewerInventory);
            if (key != null) {
                brewedPotionSlots.remove(key);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCauldronLevelChange(CauldronLevelChangeEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (event.getNewLevel() > event.getOldLevel()) {
            guildService.recordProgress(player, TaskType.FILL_CAULDRON, event.getBlock().getType(), null, 1);
        } else if (event.getNewLevel() < event.getOldLevel()) {
            guildService.recordProgress(player, TaskType.EMPTY_CAULDRON, event.getBlock().getType(), null, 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreed(EntityBreedEvent event) {
        if (event.getBreeder() instanceof Player player) {
            EntityType type = event.getEntityType();
            guildService.recordProgress(player, TaskType.BREED_ANIMAL, null, type, 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onShear(PlayerShearEntityEvent event) {
        guildService.recordProgress(event.getPlayer(), TaskType.SHEAR_ENTITY, null, event.getEntity().getType(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEntity(PlayerBucketEntityEvent event) {
        guildService.recordProgress(event.getPlayer(), TaskType.BUCKET_ENTITY, event.getEntityBucket().getType(), event.getEntity().getType(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLeash(PlayerLeashEntityEvent event) {
        guildService.recordProgress(event.getPlayer(), TaskType.LEASH_ENTITY, Material.LEAD, event.getEntity().getType(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEggThrow(PlayerEggThrowEvent event) {
        if (!event.isHatching() || event.getNumHatches() <= 0) {
            return;
        }
        guildService.recordProgress(event.getPlayer(), TaskType.HATCH_EGG, Material.EGG, event.getHatchingType(), event.getNumHatches());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDeath(EntityDeathEvent event) {
        Entity causingEntity = event.getDamageSource().getCausingEntity();
        if (causingEntity instanceof Player player) {
            guildService.recordProgress(player, TaskType.KILL_MOB, null, event.getEntityType(), 1);
            if (isBossTaskMob(event.getEntityType())) {
                guildService.recordProgress(player, TaskType.KILL_BOSS, null, event.getEntityType(), 1);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        Player player = attackingPlayer(event.getDamager());
        if (player == null || event.getFinalDamage() <= 0D) {
            return;
        }
        guildService.recordProgress(player, TaskType.DEAL_DAMAGE, null, event.getEntityType(), Math.max(1, (int) Math.ceil(event.getFinalDamage())));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        ProjectileSource shooter = event.getEntity().getShooter();
        if (shooter instanceof Player player) {
            guildService.recordProgress(player, TaskType.USE_PROJECTILE, null, event.getEntityType(), 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplosionPrime(ExplosionPrimeEvent event) {
        if (event.getEntity() instanceof TNTPrimed tnt && tnt.getSource() instanceof Player player) {
            guildService.recordProgress(player, TaskType.TRIGGER_EXPLOSION, Material.TNT, event.getEntityType(), 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTotemUse(EntityResurrectEvent event) {
        if (event.getEntity() instanceof Player player && event.getHand() != null) {
            guildService.recordProgress(player, TaskType.USE_TOTEM, Material.TOTEM_OF_UNDYING, null, 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTame(EntityTameEvent event) {
        if (event.getOwner() instanceof Player player) {
            guildService.recordProgress(player, TaskType.TAME_ANIMAL, null, event.getEntityType(), 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRaidTrigger(RaidTriggerEvent event) {
        guildService.recordProgress(event.getPlayer(), TaskType.TRIGGER_RAID, null, null, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRaidFinish(RaidFinishEvent event) {
        for (Player winner : event.getWinners()) {
            guildService.recordProgress(winner, TaskType.COMPLETE_RAID, null, null, 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!event.hasChangedBlock() || event.getTo() == null) {
            return;
        }
        recordMovementTasks(event);
        Biome fromBiome = event.getFrom().getBlock().getBiome();
        Biome toBiome = event.getTo().getBlock().getBiome();
        if (fromBiome == toBiome) {
            return;
        }
        guildService.recordProgress(event.getPlayer(), TaskType.VISIT_BIOME, null, null, biomeKey(toBiome), Set.of(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        World.Environment environment = event.getPlayer().getWorld().getEnvironment();
        guildService.recordProgress(event.getPlayer(), TaskType.ENTER_DIMENSION, null, null, environment.name(), Set.of(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (event.getCause() == PlayerTeleportEvent.TeleportCause.ENDER_PEARL) {
            guildService.recordProgress(event.getPlayer(), TaskType.USE_ENDER_PEARL, Material.ENDER_PEARL, null, 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEnchant(EnchantItemEvent event) {
        Set<String> enchantments = event.getEnchantsToAdd().keySet().stream()
                .map(Enchantment::getKey)
                .map(key -> key.getKey().toUpperCase().replace('-', '_'))
                .collect(java.util.stream.Collectors.toSet());
        if (enchantments.isEmpty()) {
            return;
        }
        guildService.recordProgress(
                event.getEnchanter(),
                TaskType.ENCHANT_ITEM,
                event.getItem().getType(),
                null,
                null,
                enchantments,
                1
        );
        refundLibrarianEnchantingXp(event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemConsume(PlayerItemConsumeEvent event) {
        applyChefFoodEffect(event.getPlayer(), event.getItem());
        guildService.recordProgress(
                event.getPlayer(),
                TaskType.CONSUME_ITEM,
                event.getItem().getType(),
                null,
                potionType(event.getItem()),
                1
        );
        if (!PREPARED_FOODS.contains(event.getItem().getType())) {
            return;
        }
        double chance = buffService.eventPerkValue(event.getPlayer(), WELL_FED_PERK);
        if (chance <= 0D || random.nextDouble() >= Math.min(1D, chance)) {
            return;
        }
        event.getPlayer().addPotionEffect(new PotionEffect(PotionEffectType.SATURATION, WELL_FED_DURATION_TICKS, 0, true, false, true));
    }

    @SuppressWarnings("removal")
    private String biomeKey(Biome biome) {
        return biome.name();
    }

    private void recordMovementTasks(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        Location to = event.getTo();
        if (to == null) {
            return;
        }
        refreshWoodlandCamouflage(player, to);
        if (changedChunk(event.getFrom(), to)) {
            Chunk chunk = to.getChunk();
            if (isUninhabitedChunk(chunk)) {
                guildService.recordProgress(player, TaskType.VISIT_UNINHABITED_CHUNK, null, null, 1);
            }
        }
        Entity vehicle = player.getVehicle();
        if (vehicle != null && isRideableAnimal(vehicle.getType())) {
            guildService.recordProgress(player, TaskType.RIDE_DISTANCE, null, vehicle.getType(), 1);
        }
        if (player.isSwimming() || player.isInWater()) {
            guildService.recordProgress(player, TaskType.SWIM_DISTANCE, null, null, 1);
        }
    }

    private boolean changedChunk(Location from, Location to) {
        return !from.getWorld().equals(to.getWorld())
                || from.getBlockX() >> 4 != to.getBlockX() >> 4
                || from.getBlockZ() >> 4 != to.getBlockZ() >> 4;
    }

    static boolean isUninhabitedChunk(Chunk chunk) {
        return chunk.getInhabitedTime() == 0L;
    }

    private void refreshWoodlandCamouflage(Player player, Location location) {
        long now = System.currentTimeMillis();
        Long lastRefresh = woodlandCamouflageRefresh.get(player.getUniqueId());
        if (lastRefresh != null && now - lastRefresh < WOODLAND_CAMOUFLAGE_REFRESH_MILLIS) {
            return;
        }
        woodlandCamouflageRefresh.put(player.getUniqueId(), now);

        double durationSeconds = buffService.eventPerkValue(player, WOODLAND_CAMOUFLAGE_PERK);
        if (durationSeconds <= 0D || !isWoodedBiome(location.getBlock().getBiome())) {
            return;
        }
        int durationTicks = Math.max(20, (int) Math.round(durationSeconds * 20D));
        player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, durationTicks, 0, true, false, true));
    }

    private String brewingStandKey(BrewerInventory inventory) {
        if (inventory.getHolder() == null) {
            return null;
        }
        return blockKey(inventory.getHolder().getBlock());
    }

    static boolean isBrewResultSlot(int rawSlot) {
        return rawSlot >= 0 && rawSlot <= 2;
    }

    static boolean removesBrewingResult(InventoryAction action) {
        return action == InventoryAction.PICKUP_ALL
                || action == InventoryAction.PICKUP_SOME
                || action == InventoryAction.PICKUP_HALF
                || action == InventoryAction.PICKUP_ONE
                || action == InventoryAction.MOVE_TO_OTHER_INVENTORY
                || action == InventoryAction.HOTBAR_MOVE_AND_READD
                || action == InventoryAction.HOTBAR_SWAP
                || action == InventoryAction.SWAP_WITH_CURSOR
                || action == InventoryAction.DROP_ALL_SLOT
                || action == InventoryAction.DROP_ONE_SLOT;
    }

    static int craftedTaskAmount(
            InventoryAction action,
            ItemStack result,
            ItemStack[] matrix,
            ItemStack[] destinationStorage
    ) {
        if (result == null || isAir(result.getType()) || result.getAmount() <= 0) {
            return 0;
        }
        int resultAmount = result.getAmount();
        int maxCrafts = maxCraftsFromMatrix(matrix);
        int availableCrafts = destinationStorage == null ? Integer.MAX_VALUE : availableCraftsForResult(result, destinationStorage);
        return craftedTaskAmount(action, resultAmount, maxCrafts, availableCrafts);
    }

    static int craftedTaskAmount(
            InventoryAction action,
            int resultAmount,
            int maxCraftsFromMatrix,
            int availableCraftsForResult
    ) {
        if (resultAmount <= 0) {
            return 0;
        }
        if (action != InventoryAction.MOVE_TO_OTHER_INVENTORY) {
            return resultAmount;
        }
        return Math.max(0, Math.min(maxCraftsFromMatrix, availableCraftsForResult)) * resultAmount;
    }

    private static int maxCraftsFromMatrix(ItemStack[] matrix) {
        if (matrix == null || matrix.length == 0) {
            return 1;
        }
        int maxCrafts = Integer.MAX_VALUE;
        boolean hasIngredient = false;
        for (ItemStack ingredient : matrix) {
            if (ingredient == null || isAir(ingredient.getType()) || ingredient.getAmount() <= 0) {
                continue;
            }
            hasIngredient = true;
            maxCrafts = Math.min(maxCrafts, ingredient.getAmount());
        }
        return hasIngredient ? maxCrafts : 1;
    }

    private static int availableCraftsForResult(ItemStack result, ItemStack[] destinationStorage) {
        int capacity = 0;
        int resultAmount = Math.max(1, result.getAmount());
        int maxStackSize = Math.max(1, result.getMaxStackSize());
        for (ItemStack destination : destinationStorage) {
            if (destination == null || isAir(destination.getType())) {
                capacity += maxStackSize;
            } else if (destination.isSimilar(result) && destination.getAmount() < maxStackSize) {
                capacity += maxStackSize - destination.getAmount();
            }
        }
        return capacity / resultAmount;
    }

    private static boolean isAir(Material material) {
        return material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR;
    }

    static boolean isPotion(ItemStack item) {
        return item != null && isPotionMaterial(item.getType()) && item.getAmount() > 0;
    }

    static boolean isPotionMaterial(Material material) {
        return material == Material.POTION
                || material == Material.SPLASH_POTION
                || material == Material.LINGERING_POTION;
    }

    static PotionType potionType(ItemStack item) {
        if (!isPotion(item) || !(item.getItemMeta() instanceof PotionMeta potionMeta) || !potionMeta.hasBasePotionType()) {
            return null;
        }
        return potionMeta.getBasePotionType();
    }

    private Player attackingPlayer(Entity damager) {
        if (damager instanceof Player player) {
            return player;
        }
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Player player) {
            return player;
        }
        return null;
    }

    static boolean isBossTaskMob(EntityType entityType) {
        return BOSS_TASK_MOBS.contains(entityType);
    }

    static boolean isMilkableAnimal(EntityType entityType) {
        return MILKABLE_ANIMALS.contains(entityType);
    }

    static boolean isFishingTreasure(Material material) {
        return FISHING_TREASURE.contains(material);
    }

    static boolean isFishingJunk(Material material) {
        return FISHING_JUNK.contains(material);
    }

    static boolean isStrippableLog(Material material) {
        String name = material.name();
        return !name.startsWith("STRIPPED_")
                && (name.endsWith("_LOG")
                || name.endsWith("_WOOD")
                || name.endsWith("_STEM")
                || name.endsWith("_HYPHAE"));
    }

    static boolean isRedstoneActivator(Material material) {
        String name = material.name();
        return material == Material.LEVER
                || material == Material.TRIPWIRE_HOOK
                || name.endsWith("_BUTTON")
                || name.endsWith("_PRESSURE_PLATE");
    }

    static boolean isPoweredComponent(Material material) {
        String name = material.name();
        return material == Material.REDSTONE_WIRE
                || material == Material.REDSTONE_TORCH
                || material == Material.REDSTONE_WALL_TORCH
                || material == Material.REDSTONE_BLOCK
                || material == Material.REPEATER
                || material == Material.COMPARATOR
                || material == Material.OBSERVER
                || material == Material.PISTON
                || material == Material.STICKY_PISTON
                || material == Material.DISPENSER
                || material == Material.DROPPER
                || material == Material.HOPPER
                || material == Material.CRAFTER
                || material == Material.TARGET
                || material == Material.LEVER
                || material == Material.TRIPWIRE_HOOK
                || material == Material.DAYLIGHT_DETECTOR
                || material == Material.LIGHTNING_ROD
                || material == Material.SCULK_SENSOR
                || material == Material.CALIBRATED_SCULK_SENSOR
                || material == Material.TNT
                || name.endsWith("_RAIL")
                || name.endsWith("_BUTTON")
                || name.endsWith("_PRESSURE_PLATE")
                || name.endsWith("COPPER_BULB");
    }

    static boolean isRedstoneComponent(Material material) {
        String name = material.name();
        return isPoweredComponent(material)
                || material == Material.REDSTONE_LAMP
                || material == Material.NOTE_BLOCK
                || material == Material.JUKEBOX
                || material == Material.TRAPPED_CHEST
                || name.endsWith("_RAIL")
                || name.endsWith("_MINECART")
                || name.endsWith("COPPER_CHEST")
                || name.endsWith("COPPER_GRATE")
                || name.endsWith("COPPER_DOOR")
                || name.endsWith("COPPER_TRAPDOOR")
                || name.endsWith("COPPER_GOLEM_STATUE");
    }

    static boolean shouldCancelEngineerRedstoneToolDamage(
            Material damagedTool,
            BlockWorkContext context,
            long nowMillis,
            boolean precisionDisassemblyEnabled
    ) {
        if (!precisionDisassemblyEnabled || context == null || damagedTool == null) {
            return false;
        }
        return context.tool() == damagedTool
                && isRedstoneComponent(context.material())
                && nowMillis - context.createdAtMillis() <= BLOCK_WORK_CONTEXT_TTL_MILLIS;
    }

    static boolean shouldCancelEngineerRedstoneToolDamage(
            Material damagedTool,
            Material brokenMaterial,
            Material breakTool,
            long createdAtMillis,
            long nowMillis,
            boolean precisionDisassemblyEnabled
    ) {
        return shouldCancelEngineerRedstoneToolDamage(
                damagedTool,
                new BlockWorkContext(brokenMaterial, breakTool, false, createdAtMillis),
                nowMillis,
                precisionDisassemblyEnabled
        );
    }

    private static boolean shouldCancelEngineerRedstoneToolDamage(
            Player player,
            Material damagedTool,
            BlockWorkContext context,
            long nowMillis,
            boolean precisionDisassemblyEnabled
    ) {
        return player.getGameMode() != GameMode.CREATIVE
                && shouldCancelEngineerRedstoneToolDamage(damagedTool, context, nowMillis, precisionDisassemblyEnabled);
    }

    static Material cropRenewalSeed(Material crop) {
        return switch (crop) {
            case WHEAT -> Material.WHEAT_SEEDS;
            case CARROTS -> Material.CARROT;
            case POTATOES -> Material.POTATO;
            case BEETROOTS -> Material.BEETROOT_SEEDS;
            case NETHER_WART -> Material.NETHER_WART;
            case TORCHFLOWER_CROP -> Material.TORCHFLOWER_SEEDS;
            default -> null;
        };
    }

    static boolean isWoodedBiome(Biome biome) {
        return isWoodedBiomeName(biome.name());
    }

    static boolean isWoodedBiomeName(String name) {
        return name.contains("FOREST")
                || name.contains("TAIGA")
                || name.contains("JUNGLE")
                || name.contains("MANGROVE")
                || name.contains("CHERRY_GROVE")
                || name.contains("PALE_GARDEN")
                || name.contains("OLD_GROWTH")
                || name.contains("WOODED");
    }

    static boolean isChefEnchantableFood(ItemStack item) {
        return item != null && isChefEnchantableFood(item.getType()) && item.getAmount() > 0;
    }

    static boolean isChefEnchantableFood(Material material) {
        return CHEF_ENCHANTABLE_FOODS.contains(material);
    }

    static ItemStack enchantedChefFood(ItemStack food, String effectKey) {
        ItemStack enchanted = food.clone();
        enchanted.editMeta(meta -> applyChefFoodMeta(meta, food.getType(), effectKey));
        return enchanted;
    }

    private static void applyChefFoodMeta(ItemMeta meta, Material foodType, String effectKey) {
        PersistentDataContainer data = meta.getPersistentDataContainer();
        data.set(CHEF_FOOD_EFFECT_KEY, PersistentDataType.STRING, effectKey);
        meta.displayName(Component.text("Enchanted " + readableMaterial(foodType), NamedTextColor.GOLD));
        meta.lore(List.of(Component.text("Grants " + readableEffect(effectKey) + " when eaten.", NamedTextColor.GRAY)));
        meta.setEnchantmentGlintOverride(true);
    }

    private static String chefFoodEffect(ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return null;
        }
        return item.getItemMeta().getPersistentDataContainer().get(CHEF_FOOD_EFFECT_KEY, PersistentDataType.STRING);
    }

    private void applyChefFoodEffect(Player player, ItemStack item) {
        String effectKey = chefFoodEffect(item);
        if (effectKey == null) {
            return;
        }
        switch (effectKey) {
            case "speed" -> player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 30 * 20, 0, true, false, true));
            case "haste" -> player.addPotionEffect(new PotionEffect(PotionEffectType.HASTE, 30 * 20, 0, true, false, true));
            case "regeneration" -> player.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 8 * 20, 0, true, false, true));
            case "resistance" -> player.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 20 * 20, 0, true, false, true));
            case "absorption" -> player.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 60 * 20, 0, true, false, true));
            default -> player.addPotionEffect(new PotionEffect(PotionEffectType.SATURATION, 2 * 20, 0, true, false, true));
        }
    }

    private String randomChefFoodEffect() {
        return CHEF_FOOD_EFFECTS.get(random.nextInt(CHEF_FOOD_EFFECTS.size()));
    }

    private void replacePlainFoodWithEnchanted(Player player, Material foodType, String effectKey) {
        Map<Integer, ItemStack> leftover = player.getInventory().removeItem(new ItemStack(foodType, 1));
        if (!leftover.isEmpty()) {
            return;
        }
        giveOrDrop(player, enchantedChefFood(new ItemStack(foodType, 1), effectKey));
    }

    private static String readableMaterial(Material material) {
        String lower = material.name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
        StringBuilder builder = new StringBuilder(lower.length());
        boolean capitalize = true;
        for (char c : lower.toCharArray()) {
            if (capitalize && Character.isLetter(c)) {
                builder.append(Character.toUpperCase(c));
                capitalize = false;
            } else {
                builder.append(c);
            }
            if (c == ' ') {
                capitalize = true;
            }
        }
        return builder.toString();
    }

    private static String readableEffect(String effectKey) {
        return switch (effectKey) {
            case "speed" -> "Speed";
            case "haste" -> "Haste";
            case "regeneration" -> "Regeneration";
            case "resistance" -> "Resistance";
            case "absorption" -> "Absorption";
            default -> "Saturation";
        };
    }

    private int timberHarvestLimit(double value) {
        return Math.max(0, Math.min(TIMBER_HARVEST_HARD_LIMIT, (int) Math.floor(value)));
    }

    private List<Block> collectConnectedTreeLogs(Block origin, int limit) {
        List<Block> logs = new ArrayList<>();
        ArrayDeque<Block> queue = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        queue.add(origin);
        visited.add(blockKey(origin));

        while (!queue.isEmpty() && logs.size() < limit) {
            Block current = queue.removeFirst();
            if (!isTreeLog(current.getType())) {
                continue;
            }
            logs.add(current);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }
                        Block next = current.getRelative(dx, dy, dz);
                        if (!withinTimberHarvestRange(origin, next) || !isTreeLog(next.getType()) || !visited.add(blockKey(next))) {
                            continue;
                        }
                        queue.addLast(next);
                    }
                }
            }
        }
        return logs;
    }

    private boolean hasNaturalTreeCanopy(List<Block> logs) {
        for (Block log : logs) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -2; dy <= 3; dy++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        Block canopy = log.getRelative(dx, dy, dz);
                        if (isNaturalTreeCanopy(canopy.getType(), canopy.getBlockData())) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private boolean withinTimberHarvestRange(Block origin, Block candidate) {
        return origin.getWorld().equals(candidate.getWorld())
                && Math.abs(origin.getX() - candidate.getX()) <= TIMBER_HARVEST_HORIZONTAL_RADIUS
                && Math.abs(origin.getZ() - candidate.getZ()) <= TIMBER_HARVEST_HORIZONTAL_RADIUS
                && Math.abs(origin.getY() - candidate.getY()) <= TIMBER_HARVEST_VERTICAL_RADIUS;
    }

    private boolean sameBlock(Block first, Block second) {
        return first.getWorld().equals(second.getWorld())
                && first.getX() == second.getX()
                && first.getY() == second.getY()
                && first.getZ() == second.getZ();
    }

    private String blockKey(Block block) {
        return block.getWorld().getUID() + ":" + block.getX() + ":" + block.getY() + ":" + block.getZ();
    }

    private BlockPosition blockPosition(Block block) {
        return new BlockPosition(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    private void trackPlacedBlock(Player player, Block block) {
        long now = System.currentTimeMillis();
        prunePlacedBlockLedger(now);
        placedBlocks.put(blockPosition(block), new PlacedBlockRecord(player.getUniqueId(), block.getType(), now));
    }

    private boolean removePlacedBlock(Block block) {
        PlacedBlockRecord record = placedBlocks.remove(blockPosition(block));
        return shouldSuppressBreakProgress(record, block.getType());
    }

    private void confirmMaturePlacedBlockProgress() {
        long now = System.currentTimeMillis();
        prunePlacedBlockLedger(now);
        Iterator<Map.Entry<BlockPosition, PlacedBlockRecord>> iterator = placedBlocks.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<BlockPosition, PlacedBlockRecord> entry = iterator.next();
            PlacedBlockRecord record = entry.getValue();
            if (record.progressRecorded()) {
                continue;
            }
            BlockPosition position = entry.getKey();
            World world = Bukkit.getWorld(position.worldId());
            if (world == null) {
                continue;
            }
            Material currentMaterial = world.getBlockAt(position.x(), position.y(), position.z()).getType();
            if (currentMaterial != record.material()) {
                iterator.remove();
                continue;
            }
            if (!shouldConfirmPlacedBlockProgress(record, record.playerId(), record.material(), currentMaterial, now)) {
                continue;
            }
            Player player = Bukkit.getPlayer(record.playerId());
            if (player == null) {
                continue;
            }
            guildService.recordProgress(player, TaskType.PLACE_BLOCK, record.material(), null, 1);
            if (isPoweredComponent(record.material())) {
                guildService.recordProgress(player, TaskType.PLACE_POWERED_COMPONENT, record.material(), null, 1);
            }
            entry.setValue(record.withProgressRecorded());
        }
    }

    private void prunePlacedBlockLedger(long nowMillis) {
        Iterator<Map.Entry<BlockPosition, PlacedBlockRecord>> iterator = placedBlocks.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<BlockPosition, PlacedBlockRecord> entry = iterator.next();
            if (nowMillis - entry.getValue().placedAtMillis() > PLACED_BLOCK_LEDGER_RETENTION_MILLIS) {
                iterator.remove();
            }
        }
        while (placedBlocks.size() > MAX_TRACKED_PLACED_BLOCKS) {
            Iterator<BlockPosition> keys = placedBlocks.keySet().iterator();
            if (!keys.hasNext()) {
                return;
            }
            keys.next();
            keys.remove();
        }
    }

    static boolean shouldSuppressBreakProgress(PlacedBlockRecord record, Material brokenMaterial) {
        return record != null && record.material() == brokenMaterial;
    }

    static boolean shouldConfirmPlacedBlockProgress(
            PlacedBlockRecord record,
            UUID playerId,
            Material placedMaterial,
            Material currentMaterial,
            long nowMillis
    ) {
        return record != null
                && !record.progressRecorded()
                && record.playerId().equals(playerId)
                && record.material() == placedMaterial
                && currentMaterial == placedMaterial
                && nowMillis - record.placedAtMillis() >= placedBlockTaskMaturityMillis();
    }

    static long placedBlockTaskMaturityMillis() {
        return PLACED_BLOCK_TASK_MATURITY_TICKS * 50L;
    }

    static boolean isTreeLog(Material material) {
        return TIMBER_LOGS.contains(material.name());
    }

    private void rememberBlockWork(Player player, Block block, Material tool) {
        boolean naturalTree = isTreeLog(block.getType()) && hasNaturalTreeCanopy(List.of(block));
        recentBlockWork.put(player.getUniqueId(), new BlockWorkContext(
                block.getType(),
                tool,
                naturalTree,
                System.currentTimeMillis()
        ));
    }

    private double guildWorkExhaustionReduction(Player player, BlockWorkContext context) {
        if (isPickaxe(context.tool()) && isMiningStaminaBlock(context.material())) {
            return buffService.eventPerkValue(player, MINING_STAMINA_PERK);
        }
        if (isAxe(context.tool()) && context.naturalTree() && isTreeLog(context.material())) {
            return buffService.eventPerkValue(player, LOGGING_STAMINA_PERK);
        }
        if (isHoe(context.tool()) && isFarmingStaminaBlock(context.material())) {
            return buffService.eventPerkValue(player, FARMING_STAMINA_PERK);
        }
        if (isRedstoneComponent(context.material())) {
            return buffService.eventPerkValue(player, ENGINEERING_STAMINA_PERK);
        }
        return 0D;
    }

    private double guildExhaustionReduction(Player player, EntityExhaustionEvent.ExhaustionReason reason) {
        double reduction = 0D;
        if (reason == EntityExhaustionEvent.ExhaustionReason.BLOCK_MINED) {
            BlockWorkContext context = recentBlockWork.get(player.getUniqueId());
            if (context != null && System.currentTimeMillis() - context.createdAtMillis() <= BLOCK_WORK_CONTEXT_TTL_MILLIS) {
                reduction = Math.max(reduction, guildWorkExhaustionReduction(player, context));
            }
        }
        if (isBuilderStaminaReason(reason, hasRecentDamage(recentFallDamage, player))) {
            reduction = Math.max(reduction, buffService.eventPerkValue(player, BUILDING_STAMINA_PERK));
        }
        if (isAnglerStaminaReason(reason)) {
            reduction = Math.max(reduction, buffService.eventPerkValue(player, SWIMMING_STAMINA_PERK));
        }
        if (isAdventurerStaminaReason(reason, hasRecentDamage(recentCombatDamage, player))) {
            reduction = Math.max(reduction, buffService.eventPerkValue(player, ADVENTURING_STAMINA_PERK));
        }
        return reduction;
    }

    static boolean isBuilderStaminaReason(EntityExhaustionEvent.ExhaustionReason reason, boolean recentFallDamage) {
        return reason == EntityExhaustionEvent.ExhaustionReason.JUMP
                || reason == EntityExhaustionEvent.ExhaustionReason.JUMP_SPRINT
                || reason == EntityExhaustionEvent.ExhaustionReason.SPRINT
                || (reason == EntityExhaustionEvent.ExhaustionReason.DAMAGED && recentFallDamage);
    }

    static boolean isAnglerStaminaReason(EntityExhaustionEvent.ExhaustionReason reason) {
        return reason == EntityExhaustionEvent.ExhaustionReason.SWIM
                || reason == EntityExhaustionEvent.ExhaustionReason.WALK_ON_WATER
                || reason == EntityExhaustionEvent.ExhaustionReason.WALK_UNDERWATER;
    }

    static boolean isAdventurerStaminaReason(EntityExhaustionEvent.ExhaustionReason reason, boolean recentCombatDamage) {
        return reason == EntityExhaustionEvent.ExhaustionReason.ATTACK
                || reason == EntityExhaustionEvent.ExhaustionReason.JUMP_SPRINT
                || reason == EntityExhaustionEvent.ExhaustionReason.SPRINT
                || (reason == EntityExhaustionEvent.ExhaustionReason.DAMAGED && recentCombatDamage);
    }

    static boolean isMiningStaminaBlock(Material material) {
        if (Bukkit.getServer() == null) {
            return isFallbackMiningStaminaBlock(material);
        }
        try {
            return Tag.MINEABLE_PICKAXE.isTagged(material);
        } catch (ExceptionInInitializerError | NoClassDefFoundError | IllegalStateException | NullPointerException ex) {
            return isFallbackMiningStaminaBlock(material);
        }
    }

    static boolean isFarmingStaminaBlock(Material material) {
        return isKnownFarmingStaminaBlock(material) || isCropTag(material);
    }

    private static boolean isCropTag(Material material) {
        if (Bukkit.getServer() == null) {
            return false;
        }
        try {
            return Tag.CROPS.isTagged(material);
        } catch (ExceptionInInitializerError | NoClassDefFoundError | IllegalStateException | NullPointerException ex) {
            return false;
        }
    }

    private static boolean isKnownFarmingStaminaBlock(Material material) {
        return material == Material.BEETROOTS
                || material == Material.BAMBOO
                || material == Material.CACTUS
                || material == Material.CARROTS
                || material == Material.COCOA
                || material == Material.MELON
                || material == Material.NETHER_WART
                || material == Material.PITCHER_CROP
                || material == Material.POTATOES
                || material == Material.PUMPKIN
                || material == Material.SUGAR_CANE
                || material == Material.SWEET_BERRY_BUSH
                || material == Material.TORCHFLOWER_CROP
                || material == Material.WHEAT;
    }

    private static boolean isFallbackMiningStaminaBlock(Material material) {
        String name = material.name();
        return name.endsWith("_ORE")
                || name.contains("AMETHYST")
                || name.contains("ANDESITE")
                || name.contains("BASALT")
                || name.contains("BLACKSTONE")
                || name.contains("CALCITE")
                || name.contains("DEEPSLATE")
                || name.contains("DIORITE")
                || name.contains("DRIPSTONE")
                || name.contains("GRANITE")
                || name.contains("OBSIDIAN")
                || name.contains("STONE")
                || name.contains("TUFF")
                || name.equals("ANCIENT_DEBRIS")
                || name.equals("NETHERRACK");
    }

    static boolean isTimberCanopyMaterial(Material material) {
        return TIMBER_CANOPY_BLOCKS.contains(material.name());
    }

    static boolean isNaturalTreeCanopy(Material material, BlockData blockData) {
        if (!isTimberCanopyMaterial(material)) {
            return false;
        }
        if (blockData instanceof Leaves leaves) {
            return !leaves.isPersistent();
        }
        return material == Material.NETHER_WART_BLOCK || material == Material.WARPED_WART_BLOCK;
    }

    private boolean isAxe(Material material) {
        return material.name().endsWith("_AXE");
    }

    private boolean isHoe(Material material) {
        return material.name().endsWith("_HOE");
    }

    private boolean canMineRelicBlock(Player player, Material material) {
        return player.getGameMode() == GameMode.SURVIVAL
                && isMinerRelicBlock(material)
                && isPickaxe(player.getInventory().getItemInMainHand().getType())
                && buffService.hasEventPerk(player, MINER_RELIC_MINING_PERK);
    }

    static boolean isMinerRelicBlock(Material material) {
        return MINER_RELIC_BLOCKS.contains(material);
    }

    static boolean dropsMinerRelicBlock(Material material) {
        return isMinerRelicBlock(material) && !MINER_NO_DROP_RELIC_BLOCKS.contains(material);
    }

    static Material harvestBountyDrop(Material material, BlockData blockData) {
        if (!(blockData instanceof Ageable ageable) || ageable.getAge() < ageable.getMaximumAge()) {
            return null;
        }
        return harvestBountyDrop(material);
    }

    static Material harvestBountyDrop(Material material) {
        return switch (material) {
            case WHEAT -> Material.WHEAT;
            case CARROTS -> Material.CARROT;
            case POTATOES -> Material.POTATO;
            case BEETROOTS -> Material.BEETROOT;
            case NETHER_WART -> Material.NETHER_WART;
            case COCOA -> Material.COCOA_BEANS;
            case TORCHFLOWER_CROP -> Material.TORCHFLOWER;
            case PITCHER_CROP -> Material.PITCHER_PLANT;
            default -> null;
        };
    }

    private boolean isPickaxe(Material material) {
        return material.name().endsWith("_PICKAXE");
    }

    private void mineCustomRelicBlock(Player player, Block block) {
        Material material = block.getType();
        block.setType(Material.AIR, true);
        if (dropsMinerRelicBlock(material)) {
            block.getWorld().dropItemNaturally(block.getLocation().add(0.5D, 0.5D, 0.5D), new ItemStack(material, 1));
        }
        ItemStack tool = player.getInventory().getItemInMainHand();
        player.getInventory().setItemInMainHand(tool.damage(1, player));
    }

    private void refundLibrarianEnchantingXp(EnchantItemEvent event) {
        double refundRate = buffService.eventPerkValue(event.getEnchanter(), ENCHANTING_XP_REFUND_PERK);
        if (refundRate <= 0D || event.getExpLevelCost() <= 0) {
            return;
        }
        int bottles = enchantingXpRefundBottleCount(event.getEnchanter().getLevel(), event.getExpLevelCost(), refundRate);
        if (bottles <= 0) {
            return;
        }
        giveOrDrop(event.getEnchanter(), new ItemStack(Material.EXPERIENCE_BOTTLE, Math.min(64, bottles)));
    }

    static int enchantingXpRefundBottleCount(int currentLevel, int levelCost, double refundRate) {
        if (levelCost <= 0 || refundRate <= 0D) {
            return 0;
        }
        int spentExperience = experienceForSpentLevels(currentLevel, levelCost);
        return Math.max(1, Math.min(64, (int) Math.ceil(spentExperience * Math.min(1D, refundRate) / EXPERIENCE_BOTTLE_AVERAGE_XP)));
    }

    private static int experienceForSpentLevels(int currentLevel, int levelCost) {
        return totalExperienceForLevel(currentLevel) - totalExperienceForLevel(Math.max(0, currentLevel - levelCost));
    }

    private static int totalExperienceForLevel(int level) {
        if (level <= 16) {
            return level * level + 6 * level;
        }
        if (level <= 31) {
            return (5 * level * level - 81 * level + 720) / 2;
        }
        return (9 * level * level - 325 * level + 4440) / 2;
    }

    private void giveOrDrop(Player player, ItemStack item) {
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(item);
        overflow.values().forEach(extra -> player.getWorld().dropItemNaturally(player.getLocation(), extra));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFarmlandTrample(PlayerInteractEvent event) {
        if (event.getAction() != Action.PHYSICAL || event.getClickedBlock() == null) {
            return;
        }
        if (event.getClickedBlock().getType() == Material.FARMLAND && buffService.hasEventPerk(event.getPlayer(), "no_crop_trample")) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMilking(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND
                || event.getPlayer().getInventory().getItemInMainHand().getType() != Material.BUCKET
                || !isMilkableAnimal(event.getRightClicked().getType())) {
            return;
        }
        guildService.recordProgress(event.getPlayer(), TaskType.MILK_ENTITY, Material.MILK_BUCKET, event.getRightClicked().getType(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTaskInteraction(PlayerInteractEvent event) {
        Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return;
        }
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getHand() == EquipmentSlot.HAND) {
            if (isAxe(event.getPlayer().getInventory().getItemInMainHand().getType()) && isStrippableLog(clicked.getType())) {
                guildService.recordProgress(event.getPlayer(), TaskType.STRIP_LOG, clicked.getType(), null, 1);
            }
            if (isRedstoneActivator(clicked.getType())) {
                guildService.recordProgress(event.getPlayer(), TaskType.ACTIVATE_REDSTONE, clicked.getType(), null, 1);
            }
        } else if (event.getAction() == Action.PHYSICAL && isRedstoneActivator(clicked.getType())) {
            guildService.recordProgress(event.getPlayer(), TaskType.ACTIVATE_REDSTONE, clicked.getType(), null, 1);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMinerRelicInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.LEFT_CLICK_BLOCK || event.getClickedBlock() == null) {
            return;
        }
        Block block = event.getClickedBlock();
        if (!MINER_CUSTOM_BREAK_BLOCKS.contains(block.getType()) || !canMineRelicBlock(event.getPlayer(), block.getType())) {
            return;
        }
        event.setCancelled(true);
        Material material = block.getType();
        boolean playerPlaced = removePlacedBlock(block);
        mineCustomRelicBlock(event.getPlayer(), block);
        if (!playerPlaced) {
            guildService.recordProgress(event.getPlayer(), TaskType.BREAK_BLOCK, material, null, 1);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPassiveDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            rememberDamageContext(event, player);
            applyPlayerPassiveDamageReduction(event, player);
            return;
        }
        applyAnimalBondDamageReduction(event);
    }

    private void applyPlayerPassiveDamageReduction(EntityDamageEvent event, Player player) {
        if (event.getCause() == EntityDamageEvent.DamageCause.FALL) {
            reduceDamage(event, buffService.eventPerkValue(player, REDUCE_FALL_DAMAGE_PERK));
        }
        if (event.getCause() == EntityDamageEvent.DamageCause.FALL && isNearScaffolding(player)) {
            reduceDamage(event, buffService.eventPerkValue(player, SCAFFOLD_SAFETY_PERK));
        }
        if (isCaveHazard(event.getCause()) && isUnderground(player)) {
            reduceDamage(event, buffService.eventPerkValue(player, CAVE_HARDENED_PERK));
        }
        if (isOceanVeteranDamage(event)) {
            reduceDamage(event, buffService.eventPerkValue(player, OCEAN_VETERAN_PERK));
        }
        if (isExplosionDamage(event.getCause())) {
            reduceDamage(event, buffService.eventPerkValue(player, BLAST_PADDING_PERK));
        }
        if (isWoodlandFootingDamage(event, player)) {
            double value = buffService.eventPerkValue(player, WOODLAND_FOOTING_PERK);
            if (event.getCause() == EntityDamageEvent.DamageCause.CONTACT && value > 0D) {
                event.setCancelled(true);
            } else {
                reduceDamage(event, value);
            }
        }
        if (isAlchemicalDamage(event.getCause())) {
            reduceDamage(event, buffService.eventPerkValue(player, ALCHEMICAL_TOLERANCE_PERK));
        }
        if (isScholarlyWardDamage(event.getCause())) {
            reduceDamage(event, buffService.eventPerkValue(player, SCHOLARLY_WARD_PERK));
        }
        if (isHostileMobDamage(event) && player.getHealth() <= maxHealth(player) * 0.5D) {
            reduceDamage(event, buffService.eventPerkValue(player, SURVIVOR_INSTINCT_PERK));
        }
    }

    private double maxHealth(Player player) {
        AttributeInstance maxHealth = player.getAttribute(Attribute.MAX_HEALTH);
        return maxHealth == null ? 20D : maxHealth.getValue();
    }

    private void applyAnimalBondDamageReduction(EntityDamageEvent event) {
        double reduction = 0D;
        if (event.getEntity() instanceof Tameable tameable
                && tameable.isTamed()
                && tameable.getOwner() instanceof Player owner
                && owner.getWorld().equals(event.getEntity().getWorld())
                && owner.getLocation().distanceSquared(event.getEntity().getLocation()) <= ANIMAL_BOND_RADIUS_BLOCKS * ANIMAL_BOND_RADIUS_BLOCKS) {
            reduction = Math.max(reduction, buffService.eventPerkValue(owner, ANIMAL_BOND_PERK));
        }
        Player rider = mountedPlayer(event.getEntity());
        if (rider != null && isRideableAnimal(event.getEntity().getType())) {
            reduction = Math.max(reduction, buffService.eventPerkValue(rider, MOUNT_ENDURANCE_PERK));
        }
        reduceDamage(event, reduction);
    }

    private void rememberDamageContext(EntityDamageEvent event, Player player) {
        UUID playerId = player.getUniqueId();
        long now = System.currentTimeMillis();
        if (event.getCause() == EntityDamageEvent.DamageCause.FALL) {
            recentFallDamage.put(playerId, now);
        }
        if (isHostileMobDamage(event)) {
            recentCombatDamage.put(playerId, now);
        }
    }

    private boolean hasRecentDamage(Map<UUID, Long> recentDamage, Player player) {
        Long timestamp = recentDamage.get(player.getUniqueId());
        if (timestamp == null) {
            return false;
        }
        if (System.currentTimeMillis() - timestamp <= DAMAGE_CONTEXT_TTL_MILLIS) {
            return true;
        }
        recentDamage.remove(player.getUniqueId());
        return false;
    }

    private Player mountedPlayer(Entity entity) {
        for (Entity passenger : entity.getPassengers()) {
            if (passenger instanceof Player player) {
                return player;
            }
        }
        return null;
    }

    static boolean isRideableAnimal(EntityType entityType) {
        return RIDEABLE_ANIMALS.contains(entityType);
    }

    private void reduceDamage(EntityDamageEvent event, double reduction) {
        if (reduction > 0D) {
            event.setDamage(event.getDamage() * Math.max(0D, 1D - Math.min(1D, reduction)));
        }
    }

    private boolean isCaveHazard(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.LAVA
                || cause == EntityDamageEvent.DamageCause.SUFFOCATION;
    }

    private boolean isUnderground(Player player) {
        return player.getLocation().getBlockY() < Math.max(64, player.getWorld().getSeaLevel());
    }

    private boolean isOceanVeteranDamage(EntityDamageEvent event) {
        Entity causingEntity = event.getDamageSource().getCausingEntity();
        return event.getCause() == EntityDamageEvent.DamageCause.DROWNING
                || (causingEntity != null && OCEAN_HOSTILE_MOBS.contains(causingEntity.getType()));
    }

    private boolean isExplosionDamage(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                || cause == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION;
    }

    private boolean isWoodlandFootingDamage(EntityDamageEvent event, Player player) {
        return event.getCause() == EntityDamageEvent.DamageCause.FREEZE
                || (event.getCause() == EntityDamageEvent.DamageCause.CONTACT && isInSweetBerryBush(player));
    }

    private boolean isInSweetBerryBush(Player player) {
        return player.getLocation().getBlock().getType() == Material.SWEET_BERRY_BUSH
                || player.getEyeLocation().getBlock().getType() == Material.SWEET_BERRY_BUSH;
    }

    private boolean isNearScaffolding(Player player) {
        Location location = player.getLocation();
        World world = location.getWorld();
        int baseX = location.getBlockX();
        int baseY = location.getBlockY();
        int baseZ = location.getBlockZ();
        for (int x = baseX - 1; x <= baseX + 1; x++) {
            for (int y = baseY - 1; y <= baseY; y++) {
                for (int z = baseZ - 1; z <= baseZ + 1; z++) {
                    if (world.getBlockAt(x, y, z).getType() == Material.SCAFFOLDING) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean isAlchemicalDamage(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.POISON
                || cause == EntityDamageEvent.DamageCause.WITHER
                || cause == EntityDamageEvent.DamageCause.STARVATION;
    }

    static boolean isScholarlyWardDamage(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.MAGIC
                || cause == EntityDamageEvent.DamageCause.DRAGON_BREATH
                || cause == EntityDamageEvent.DamageCause.SONIC_BOOM;
    }

    private boolean isHostileMobDamage(EntityDamageEvent event) {
        return event.getDamageSource().getCausingEntity() instanceof Monster;
    }

    private record BlockWorkContext(Material material, Material tool, boolean naturalTree, long createdAtMillis) {
    }

    record BlockPosition(UUID worldId, int x, int y, int z) {
    }

    record PlacedBlockRecord(UUID playerId, Material material, long placedAtMillis, boolean progressRecorded) {
        PlacedBlockRecord(UUID playerId, Material material, long placedAtMillis) {
            this(playerId, material, placedAtMillis, false);
        }

        PlacedBlockRecord withProgressRecorded() {
            return new PlacedBlockRecord(playerId, material, placedAtMillis, true);
        }
    }
}
