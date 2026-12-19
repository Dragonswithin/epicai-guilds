package ai.epic.guilds.listener;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

/**
 * Tests the server-free decisions inside {@link TaskProgressListener}: session
 * state cleanup on join, the placed-block ledger, craft amounts, tree and
 * wooded-biome recognition, and which blocks, items, entities and actions each
 * Passive Perk applies to. Event handlers that need a running server are not
 * covered here.
 */
class TaskProgressListenerTest {
    @Test
    void replacementJoinClearsOnlyTheJoiningPlayersSessionState() {
        UUID joiningPlayer = UUID.randomUUID();
        UUID otherPlayer = UUID.randomUUID();
        Set<UUID> activeWork = new HashSet<>(Set.of(joiningPlayer, otherPlayer));
        Map<UUID, String> recentBlockWork = new HashMap<>(Map.of(
                joiningPlayer, "old-block",
                otherPlayer, "other-block"
        ));
        Map<UUID, Long> recentDamage = new HashMap<>(Map.of(
                joiningPlayer, 1L,
                otherPlayer, 2L
        ));

        TaskProgressListener.clearPlayerSessionState(
                joiningPlayer,
                activeWork,
                List.of(recentBlockWork, recentDamage)
        );

        assertThat(activeWork).containsExactly(otherPlayer);
        assertThat(recentBlockWork).containsExactly(Map.entry(otherPlayer, "other-block"));
        assertThat(recentDamage).containsExactly(Map.entry(otherPlayer, 2L));
    }

    @Test
    void enchantingXpRefundUsesSpentExperienceValue() {
        assertThat(TaskProgressListener.enchantingXpRefundBottleCount(30, 3, 0.1D)).isEqualTo(5);
        assertThat(TaskProgressListener.enchantingXpRefundBottleCount(5, 1, 0.1D)).isEqualTo(1);
        assertThat(TaskProgressListener.enchantingXpRefundBottleCount(100, 30, 1D)).isEqualTo(64);
        assertThat(TaskProgressListener.enchantingXpRefundBottleCount(30, 3, 0D)).isZero();
    }

    @Test
    void minerRelicMiningOnlyAllowsSurvivalRelicBlocks() {
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.BEDROCK)).isTrue();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.BUDDING_AMETHYST)).isTrue();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.END_PORTAL_FRAME)).isTrue();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.REINFORCED_DEEPSLATE)).isTrue();

        assertThat(TaskProgressListener.isMinerRelicBlock(Material.BARRIER)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.COMMAND_BLOCK)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.CHAIN_COMMAND_BLOCK)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.REPEATING_COMMAND_BLOCK)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.JIGSAW)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.LIGHT)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.SPAWNER)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.STRUCTURE_BLOCK)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.STRUCTURE_VOID)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.TEST_BLOCK)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.TEST_INSTANCE_BLOCK)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.TRIAL_SPAWNER)).isFalse();
        assertThat(TaskProgressListener.isMinerRelicBlock(Material.VAULT)).isFalse();
    }

    @Test
    void minerRelicMiningDoesNotDropBedrock() {
        assertThat(TaskProgressListener.dropsMinerRelicBlock(Material.BEDROCK)).isFalse();
        assertThat(TaskProgressListener.dropsMinerRelicBlock(Material.BUDDING_AMETHYST)).isTrue();
        assertThat(TaskProgressListener.dropsMinerRelicBlock(Material.END_PORTAL_FRAME)).isTrue();
        assertThat(TaskProgressListener.dropsMinerRelicBlock(Material.REINFORCED_DEEPSLATE)).isTrue();
        assertThat(TaskProgressListener.dropsMinerRelicBlock(Material.SPAWNER)).isFalse();
        assertThat(TaskProgressListener.dropsMinerRelicBlock(Material.TRIAL_SPAWNER)).isFalse();
        assertThat(TaskProgressListener.dropsMinerRelicBlock(Material.VAULT)).isFalse();
    }

    @Test
    void harvestBountyMapsCropBlocksToBonusCropItems() {
        assertThat(TaskProgressListener.harvestBountyDrop(Material.WHEAT)).isEqualTo(Material.WHEAT);
        assertThat(TaskProgressListener.harvestBountyDrop(Material.CARROTS)).isEqualTo(Material.CARROT);
        assertThat(TaskProgressListener.harvestBountyDrop(Material.POTATOES)).isEqualTo(Material.POTATO);
        assertThat(TaskProgressListener.harvestBountyDrop(Material.BEETROOTS)).isEqualTo(Material.BEETROOT);
        assertThat(TaskProgressListener.harvestBountyDrop(Material.NETHER_WART)).isEqualTo(Material.NETHER_WART);
        assertThat(TaskProgressListener.harvestBountyDrop(Material.COCOA)).isEqualTo(Material.COCOA_BEANS);
        assertThat(TaskProgressListener.harvestBountyDrop(Material.TORCHFLOWER_CROP)).isEqualTo(Material.TORCHFLOWER);
        assertThat(TaskProgressListener.harvestBountyDrop(Material.PITCHER_CROP)).isEqualTo(Material.PITCHER_PLANT);

        assertThat(TaskProgressListener.harvestBountyDrop(Material.MELON)).isNull();
        assertThat(TaskProgressListener.harvestBountyDrop(Material.WHEAT, null)).isNull();
    }

    @Test
    void staminaPerksUseGuildWorkBlockCategories() {
        assertThat(TaskProgressListener.isMiningStaminaBlock(Material.DIAMOND_ORE)).isTrue();
        assertThat(TaskProgressListener.isMiningStaminaBlock(Material.DEEPSLATE)).isTrue();
        assertThat(TaskProgressListener.isMiningStaminaBlock(Material.DIRT)).isFalse();

        assertThat(TaskProgressListener.isFarmingStaminaBlock(Material.WHEAT)).isTrue();
        assertThat(TaskProgressListener.isFarmingStaminaBlock(Material.NETHER_WART)).isTrue();
        assertThat(TaskProgressListener.isFarmingStaminaBlock(Material.BAMBOO)).isTrue();
        assertThat(TaskProgressListener.isFarmingStaminaBlock(Material.SUGAR_CANE)).isTrue();
        assertThat(TaskProgressListener.isFarmingStaminaBlock(Material.MELON)).isTrue();
        assertThat(TaskProgressListener.isFarmingStaminaBlock(Material.STONE)).isFalse();
    }

    @Test
    void naturalTreeCanopyRejectsPlayerPlacedLeaves() {
        assertThat(TaskProgressListener.isNaturalTreeCanopy(Material.OAK_LEAVES, leaves(false))).isTrue();
        assertThat(TaskProgressListener.isNaturalTreeCanopy(Material.OAK_LEAVES, leaves(true))).isFalse();
        assertThat(TaskProgressListener.isNaturalTreeCanopy(Material.NETHER_WART_BLOCK, null)).isTrue();
        assertThat(TaskProgressListener.isNaturalTreeCanopy(Material.WARPED_WART_BLOCK, null)).isTrue();
        assertThat(TaskProgressListener.isNaturalTreeCanopy(Material.OAK_LEAVES, null)).isFalse();
        assertThat(TaskProgressListener.isNaturalTreeCanopy(Material.OAK_LOG, leaves(false))).isFalse();
    }

    @Test
    void staminaPerksUseExpectedExhaustionReasons() {
        assertThat(TaskProgressListener.isBuilderStaminaReason(EntityExhaustionEvent.ExhaustionReason.JUMP, false)).isTrue();
        assertThat(TaskProgressListener.isBuilderStaminaReason(EntityExhaustionEvent.ExhaustionReason.JUMP_SPRINT, false)).isTrue();
        assertThat(TaskProgressListener.isBuilderStaminaReason(EntityExhaustionEvent.ExhaustionReason.SPRINT, false)).isTrue();
        assertThat(TaskProgressListener.isBuilderStaminaReason(EntityExhaustionEvent.ExhaustionReason.DAMAGED, true)).isTrue();
        assertThat(TaskProgressListener.isBuilderStaminaReason(EntityExhaustionEvent.ExhaustionReason.DAMAGED, false)).isFalse();
        assertThat(TaskProgressListener.isBuilderStaminaReason(EntityExhaustionEvent.ExhaustionReason.ATTACK, false)).isFalse();

        assertThat(TaskProgressListener.isAnglerStaminaReason(EntityExhaustionEvent.ExhaustionReason.SWIM)).isTrue();
        assertThat(TaskProgressListener.isAnglerStaminaReason(EntityExhaustionEvent.ExhaustionReason.WALK_ON_WATER)).isTrue();
        assertThat(TaskProgressListener.isAnglerStaminaReason(EntityExhaustionEvent.ExhaustionReason.WALK_UNDERWATER)).isTrue();
        assertThat(TaskProgressListener.isAnglerStaminaReason(EntityExhaustionEvent.ExhaustionReason.SPRINT)).isFalse();

        assertThat(TaskProgressListener.isAdventurerStaminaReason(EntityExhaustionEvent.ExhaustionReason.ATTACK, false)).isTrue();
        assertThat(TaskProgressListener.isAdventurerStaminaReason(EntityExhaustionEvent.ExhaustionReason.JUMP_SPRINT, false)).isTrue();
        assertThat(TaskProgressListener.isAdventurerStaminaReason(EntityExhaustionEvent.ExhaustionReason.SPRINT, false)).isTrue();
        assertThat(TaskProgressListener.isAdventurerStaminaReason(EntityExhaustionEvent.ExhaustionReason.DAMAGED, true)).isTrue();
        assertThat(TaskProgressListener.isAdventurerStaminaReason(EntityExhaustionEvent.ExhaustionReason.DAMAGED, false)).isFalse();
        assertThat(TaskProgressListener.isAdventurerStaminaReason(EntityExhaustionEvent.ExhaustionReason.SWIM, false)).isFalse();
    }

    @Test
    void beastmasterMountEnduranceOnlyUsesRideableAnimals() {
        assertThat(TaskProgressListener.isRideableAnimal(EntityType.HORSE)).isTrue();
        assertThat(TaskProgressListener.isRideableAnimal(EntityType.CAMEL)).isTrue();
        assertThat(TaskProgressListener.isRideableAnimal(EntityType.HAPPY_GHAST)).isTrue();
        assertThat(TaskProgressListener.isRideableAnimal(EntityType.STRIDER)).isTrue();
        assertThat(TaskProgressListener.isRideableAnimal(EntityType.COW)).isFalse();
        assertThat(TaskProgressListener.isRideableAnimal(EntityType.SHEEP)).isFalse();
    }

    @Test
    void chefEnchantedFoodOnlyUsesConsumableFoodItems() {
        assertThat(TaskProgressListener.isChefEnchantableFood(Material.COOKED_BEEF)).isTrue();
        assertThat(TaskProgressListener.isChefEnchantableFood(Material.PUMPKIN_PIE)).isTrue();
        assertThat(TaskProgressListener.isChefEnchantableFood(Material.RABBIT_STEW)).isTrue();
        assertThat(TaskProgressListener.isChefEnchantableFood(Material.CAKE)).isFalse();
        assertThat(TaskProgressListener.isChefEnchantableFood(Material.WHEAT)).isFalse();
        assertThat(TaskProgressListener.isChefEnchantableFood((ItemStack) null)).isFalse();
    }

    @Test
    void alchemistPotionMasteryOnlyAppliesToPotionRemovalActions() {
        assertThat(TaskProgressListener.isBrewResultSlot(0)).isTrue();
        assertThat(TaskProgressListener.isBrewResultSlot(2)).isTrue();
        assertThat(TaskProgressListener.isBrewResultSlot(3)).isFalse();

        assertThat(TaskProgressListener.isPotionMaterial(Material.POTION)).isTrue();
        assertThat(TaskProgressListener.isPotionMaterial(Material.SPLASH_POTION)).isTrue();
        assertThat(TaskProgressListener.isPotionMaterial(Material.LINGERING_POTION)).isTrue();
        assertThat(TaskProgressListener.isPotionMaterial(Material.GLASS_BOTTLE)).isFalse();

        assertThat(TaskProgressListener.removesBrewingResult(InventoryAction.PICKUP_ALL)).isTrue();
        assertThat(TaskProgressListener.removesBrewingResult(InventoryAction.MOVE_TO_OTHER_INVENTORY)).isTrue();
        assertThat(TaskProgressListener.removesBrewingResult(InventoryAction.DROP_ONE_SLOT)).isTrue();
        assertThat(TaskProgressListener.removesBrewingResult(InventoryAction.PLACE_ALL)).isFalse();
        assertThat(TaskProgressListener.removesBrewingResult(InventoryAction.NOTHING)).isFalse();
    }

    @Test
    void craftTaskAmountCountsShiftClickBulkCrafts() {
        assertThat(TaskProgressListener.craftedTaskAmount(
                InventoryAction.MOVE_TO_OTHER_INVENTORY,
                1,
                4,
                64
        )).isEqualTo(4);
    }

    @Test
    void craftTaskAmountMultipliesRecipeResultAmountForBulkCrafts() {
        assertThat(TaskProgressListener.craftedTaskAmount(
                InventoryAction.MOVE_TO_OTHER_INVENTORY,
                4,
                7,
                64
        )).isEqualTo(28);
    }

    @Test
    void craftTaskAmountKeepsSingleClickToOneRecipeOutput() {
        assertThat(TaskProgressListener.craftedTaskAmount(
                InventoryAction.PICKUP_ALL,
                1,
                4,
                64
        )).isEqualTo(1);
    }

    @Test
    void craftTaskAmountCapsBulkCraftsByDestinationSpace() {
        assertThat(TaskProgressListener.craftedTaskAmount(
                InventoryAction.MOVE_TO_OTHER_INVENTORY,
                1,
                4,
                1
        )).isEqualTo(1);
    }

    @Test
    void newTaskHelpersClassifyStraightforwardActions() {
        assertThat(TaskProgressListener.isBossTaskMob(EntityType.WITHER)).isTrue();
        assertThat(TaskProgressListener.isBossTaskMob(EntityType.WARDEN)).isTrue();
        assertThat(TaskProgressListener.isBossTaskMob(EntityType.ZOMBIE)).isFalse();

        assertThat(TaskProgressListener.isMilkableAnimal(EntityType.COW)).isTrue();
        assertThat(TaskProgressListener.isMilkableAnimal(EntityType.GOAT)).isTrue();
        assertThat(TaskProgressListener.isMilkableAnimal(EntityType.SHEEP)).isFalse();

        assertThat(TaskProgressListener.isFishingTreasure(Material.ENCHANTED_BOOK)).isTrue();
        assertThat(TaskProgressListener.isFishingTreasure(Material.NAME_TAG)).isFalse();
        assertThat(TaskProgressListener.isFishingJunk(Material.LILY_PAD)).isTrue();
        assertThat(TaskProgressListener.isFishingJunk(Material.COD)).isFalse();

        assertThat(TaskProgressListener.isStrippableLog(Material.OAK_LOG)).isTrue();
        assertThat(TaskProgressListener.isStrippableLog(Material.CRIMSON_HYPHAE)).isTrue();
        assertThat(TaskProgressListener.isStrippableLog(Material.STRIPPED_OAK_LOG)).isFalse();

        assertThat(TaskProgressListener.isRedstoneActivator(Material.LEVER)).isTrue();
        assertThat(TaskProgressListener.isRedstoneActivator(Material.OAK_BUTTON)).isTrue();
        assertThat(TaskProgressListener.isRedstoneActivator(Material.COBBLESTONE)).isFalse();

        assertThat(TaskProgressListener.isPoweredComponent(Material.REDSTONE_WIRE)).isTrue();
        assertThat(TaskProgressListener.isPoweredComponent(Material.OBSERVER)).isTrue();
        assertThat(TaskProgressListener.isPoweredComponent(Material.POWERED_RAIL)).isTrue();
        assertThat(TaskProgressListener.isPoweredComponent(Material.STONE)).isFalse();

        assertThat(TaskProgressListener.isRedstoneComponent(Material.REDSTONE_LAMP)).isTrue();
        assertThat(TaskProgressListener.isRedstoneComponent(Material.NOTE_BLOCK)).isTrue();
        assertThat(TaskProgressListener.isRedstoneComponent(Material.COPPER_GRATE)).isTrue();
        assertThat(TaskProgressListener.isRedstoneComponent(Material.STONE)).isFalse();
    }

    @Test
    void engineerPrecisionDisassemblyOnlyCoversRecentRedstoneComponentBreaks() {
        long now = 20_000L;
        assertThat(TaskProgressListener.shouldCancelEngineerRedstoneToolDamage(
                Material.IRON_PICKAXE,
                Material.REDSTONE_LAMP,
                Material.IRON_PICKAXE,
                now - 500L,
                now,
                true
        )).isTrue();
        assertThat(TaskProgressListener.shouldCancelEngineerRedstoneToolDamage(
                Material.IRON_PICKAXE,
                Material.STONE,
                Material.IRON_PICKAXE,
                now - 500L,
                now,
                true
        )).isFalse();
        assertThat(TaskProgressListener.shouldCancelEngineerRedstoneToolDamage(
                Material.IRON_PICKAXE,
                Material.REDSTONE_LAMP,
                Material.IRON_AXE,
                now - 500L,
                now,
                true
        )).isFalse();
        assertThat(TaskProgressListener.shouldCancelEngineerRedstoneToolDamage(
                Material.IRON_PICKAXE,
                Material.REDSTONE_LAMP,
                Material.IRON_PICKAXE,
                now - 500L,
                now,
                false
        )).isFalse();
    }

    @Test
    void cropRenewalOnlyUsesSimpleReplantableCrops() {
        assertThat(TaskProgressListener.cropRenewalSeed(Material.WHEAT)).isEqualTo(Material.WHEAT_SEEDS);
        assertThat(TaskProgressListener.cropRenewalSeed(Material.CARROTS)).isEqualTo(Material.CARROT);
        assertThat(TaskProgressListener.cropRenewalSeed(Material.POTATOES)).isEqualTo(Material.POTATO);
        assertThat(TaskProgressListener.cropRenewalSeed(Material.BEETROOTS)).isEqualTo(Material.BEETROOT_SEEDS);
        assertThat(TaskProgressListener.cropRenewalSeed(Material.NETHER_WART)).isEqualTo(Material.NETHER_WART);
        assertThat(TaskProgressListener.cropRenewalSeed(Material.TORCHFLOWER_CROP)).isEqualTo(Material.TORCHFLOWER_SEEDS);
        assertThat(TaskProgressListener.cropRenewalSeed(Material.COCOA)).isNull();
        assertThat(TaskProgressListener.cropRenewalSeed(Material.PITCHER_CROP)).isNull();
    }

    @Test
    void timberIncludesPoplarTrees() {
        assertThat(TaskProgressListener.isTreeLog(Material.POPLAR_LOG)).isTrue();
        assertThat(TaskProgressListener.isTreeLog(Material.STRIPPED_POPLAR_LOG)).isFalse();
        assertThat(TaskProgressListener.isTimberCanopyMaterial(Material.ORANGE_POPLAR_LEAVES)).isTrue();
        assertThat(TaskProgressListener.isTimberCanopyMaterial(Material.RED_POPLAR_LEAVES)).isTrue();
        assertThat(TaskProgressListener.isTimberCanopyMaterial(Material.YELLOW_POPLAR_LEAVES)).isTrue();
    }

    @Test
    void woodlandCamouflageUsesTreeHeavyBiomes() {
        assertThat(TaskProgressListener.isWoodedBiomeName("FOREST")).isTrue();
        assertThat(TaskProgressListener.isWoodedBiomeName("TAIGA")).isTrue();
        assertThat(TaskProgressListener.isWoodedBiomeName("JUNGLE")).isTrue();
        assertThat(TaskProgressListener.isWoodedBiomeName("MANGROVE_SWAMP")).isTrue();
        assertThat(TaskProgressListener.isWoodedBiomeName("DAPPLED_FOREST")).isTrue();
        assertThat(TaskProgressListener.isWoodedBiomeName("PLAINS")).isFalse();
    }

    @Test
    void playerPlacedBlockLedgerSuppressesOnlyMatchingBreakProgress() {
        UUID playerId = UUID.randomUUID();
        TaskProgressListener.PlacedBlockRecord record =
                new TaskProgressListener.PlacedBlockRecord(playerId, Material.REDSTONE_BLOCK, 0L);

        assertThat(TaskProgressListener.shouldSuppressBreakProgress(record, Material.REDSTONE_BLOCK)).isTrue();
        assertThat(TaskProgressListener.shouldSuppressBreakProgress(record, Material.STONE)).isFalse();
        assertThat(TaskProgressListener.shouldSuppressBreakProgress(null, Material.REDSTONE_BLOCK)).isFalse();
    }

    @Test
    void placedBlockProgressRequiresMatureSameOwnerSameMaterialBlock() {
        UUID playerId = UUID.randomUUID();
        long placedAt = 1_000L;
        TaskProgressListener.PlacedBlockRecord record =
                new TaskProgressListener.PlacedBlockRecord(playerId, Material.REDSTONE_BLOCK, placedAt);

        assertThat(TaskProgressListener.shouldConfirmPlacedBlockProgress(
                record,
                playerId,
                Material.REDSTONE_BLOCK,
                Material.REDSTONE_BLOCK,
                placedAt + TaskProgressListener.placedBlockTaskMaturityMillis() - 1
        )).isFalse();
        assertThat(TaskProgressListener.shouldConfirmPlacedBlockProgress(
                record,
                playerId,
                Material.REDSTONE_BLOCK,
                Material.REDSTONE_BLOCK,
                placedAt + TaskProgressListener.placedBlockTaskMaturityMillis()
        )).isTrue();
        assertThat(TaskProgressListener.shouldConfirmPlacedBlockProgress(
                record,
                UUID.randomUUID(),
                Material.REDSTONE_BLOCK,
                Material.REDSTONE_BLOCK,
                placedAt + TaskProgressListener.placedBlockTaskMaturityMillis()
        )).isFalse();
        assertThat(TaskProgressListener.shouldConfirmPlacedBlockProgress(
                record,
                playerId,
                Material.REDSTONE_BLOCK,
                Material.AIR,
                placedAt + TaskProgressListener.placedBlockTaskMaturityMillis()
        )).isFalse();
        assertThat(TaskProgressListener.shouldConfirmPlacedBlockProgress(
                record.withProgressRecorded(),
                playerId,
                Material.REDSTONE_BLOCK,
                Material.REDSTONE_BLOCK,
                placedAt + TaskProgressListener.placedBlockTaskMaturityMillis()
        )).isFalse();
    }

    @Test
    void uninhabitedChunkTasksRequireExactlyZeroInhabitedTime() {
        assertThat(TaskProgressListener.isUninhabitedChunk(chunkWithInhabitedTime(0))).isTrue();
        assertThat(TaskProgressListener.isUninhabitedChunk(chunkWithInhabitedTime(1))).isFalse();
        assertThat(TaskProgressListener.isUninhabitedChunk(chunkWithInhabitedTime(20))).isFalse();
    }

    @Test
    void scholarlyWardCoversMagicDragonBreathAndSonicBoom() {
        assertThat(TaskProgressListener.isScholarlyWardDamage(EntityDamageEvent.DamageCause.MAGIC)).isTrue();
        assertThat(TaskProgressListener.isScholarlyWardDamage(EntityDamageEvent.DamageCause.DRAGON_BREATH)).isTrue();
        assertThat(TaskProgressListener.isScholarlyWardDamage(EntityDamageEvent.DamageCause.SONIC_BOOM)).isTrue();
        assertThat(TaskProgressListener.isScholarlyWardDamage(EntityDamageEvent.DamageCause.ENTITY_ATTACK)).isFalse();
        assertThat(TaskProgressListener.isScholarlyWardDamage(EntityDamageEvent.DamageCause.POISON)).isFalse();
    }

    private static Leaves leaves(boolean persistent) {
        return (Leaves) Proxy.newProxyInstance(
                Leaves.class.getClassLoader(),
                new Class<?>[] { Leaves.class },
                (proxy, method, args) -> {
                    if (method.getName().equals("isPersistent")) {
                        return persistent;
                    }
                    throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    private static Chunk chunkWithInhabitedTime(long inhabitedTime) {
        return (Chunk) Proxy.newProxyInstance(
                Chunk.class.getClassLoader(),
                new Class<?>[] { Chunk.class },
                (proxy, method, args) -> {
                    if (method.getName().equals("getInhabitedTime")) {
                        return inhabitedTime;
                    }
                    throw new UnsupportedOperationException(method.getName());
                }
        );
    }
}
