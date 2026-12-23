package ai.epic.guilds.service;

import static ai.epic.guilds.service.GuildLevelText.boostName;
import static ai.epic.guilds.service.GuildLevelText.guildRank;
import static ai.epic.guilds.service.GuildLevelText.passivePerkDetail;
import static ai.epic.guilds.service.GuildLevelText.passivePerkName;
import static ai.epic.guilds.service.GuildLevelText.prettyKey;
import static ai.epic.guilds.service.GuildLevelText.roman;
import static ai.epic.guilds.service.GuildLevelText.wholeOrDecimal;

import ai.epic.guilds.api.GuildAssignmentSnapshot;
import ai.epic.guilds.api.event.GuildAssignmentTurnInCommittedEvent;
import ai.epic.guilds.api.event.GuildAssignmentTurnInEvent;
import ai.epic.guilds.api.event.GuildBoostUseCommittedEvent;
import ai.epic.guilds.api.event.GuildBoostUseEvent;
import ai.epic.guilds.api.event.GuildKitClaimCommittedEvent;
import ai.epic.guilds.api.event.GuildKitClaimEvent;
import ai.epic.guilds.api.event.GuildShopPurchaseCommittedEvent;
import ai.epic.guilds.EpicAiGuildsFeatures;
import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentItemAmount;
import ai.epic.guilds.domain.AssignmentSelector;
import ai.epic.guilds.domain.AssignmentStatus;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.BuffDefinition;
import ai.epic.guilds.domain.BuffType;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.economy.GuildEconomy;
import ai.epic.guilds.economy.ShopPricing;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.GuildRules;
import ai.epic.guilds.domain.GuildShopClearResult;
import ai.epic.guilds.domain.GuildShopListings;
import ai.epic.guilds.domain.GuildWorkDefinition;
import ai.epic.guilds.domain.GuildWorkPerk;
import ai.epic.guilds.domain.GuildWorkPerkType;
import ai.epic.guilds.domain.GuildWorkPlacement;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.JoinRequirement;
import ai.epic.guilds.domain.KitItemDefinition;
import ai.epic.guilds.domain.KitItemLootTable;
import ai.epic.guilds.domain.KitCooldown;
import ai.epic.guilds.domain.KitDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.domain.Leveling;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.PlayerRecovery;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.spi.MutationBoundary;
import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import ai.epic.guilds.storage.AtomicBenefitReceiptCommitResult;
import ai.epic.guilds.storage.AtomicBenefitReceiptPrepareResult;
import ai.epic.guilds.storage.AssignmentProgressMutation;
import ai.epic.guilds.storage.AssignmentProgressMutationResult;
import ai.epic.guilds.storage.AssignmentTurnInMutation;
import ai.epic.guilds.storage.AssignmentTurnInReceipt;
import ai.epic.guilds.storage.AssignmentTurnInReceiptFinalizationResult;
import ai.epic.guilds.storage.AssignmentTurnInReceiptPrepareResult;
import ai.epic.guilds.storage.AssignmentTurnInResult;
import ai.epic.guilds.storage.CallerOperationLookup;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.KitPackageUnpackReceipt;
import ai.epic.guilds.storage.KitPackageUnpackReceiptPrepareResult;
import ai.epic.guilds.storage.MembershipMutation;
import ai.epic.guilds.storage.MembershipMutationResult;
import ai.epic.guilds.storage.PaidMembershipReceipt;
import ai.epic.guilds.storage.PaidMembershipReceiptFinalizationResult;
import ai.epic.guilds.storage.PaidMembershipReceiptPrepareResult;
import ai.epic.guilds.storage.PlayerStateMutation;
import ai.epic.guilds.storage.PlayerStateMutationResult;
import ai.epic.guilds.storage.TrustedShopStockMutation;
import ai.epic.guilds.storage.TrustedShopStockMutationResult;
import ai.epic.guilds.util.TimeFormatter;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.view.AnvilView;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

/**
 * The guild rules behind the menus, commands, listeners and public API: player hydration and
 * recovery, membership, Assignments, Kits, Boosts, Shop stock and trusted mutations, with their
 * receipts and caches.
 *
 * <p>Shop prices come from EpicAI-Core's economy through {@link GuildEconomy}: one
 * {@link ShopPricing} per page, purchase or reference listing, and none at all (the shop sells
 * nothing, with a message) while Core cannot price one. Each committed purchase is reported to
 * Core as a player's sale.
 *
 * <p>Runs on the server thread. Storage goes through {@link GuildStorageCoordinator}, and each
 * completion comes back through {@link MainThreadHandoff}. Failure lambdas given to its
 * {@code onMain} paths can run on the storage thread after the handoff closes, so they must not
 * need the server thread.
 */
public final class GuildService {
    private static final int[] PROGRESSION_KIT_SLOTS = {18, 20, 22, 24, 26};
    private static final int PROGRESSION_BOOST_SLOT_OFFSET = 9;
    private static final int PROGRESSION_PASSIVE_PERK_SLOT_OFFSET = 18;
    private static final int BOOST_MENU_START_SLOT = 9;
    private static final int BOOST_MENU_END_SLOT = 15;
    private static final int KIT_MENU_START_SLOT = 18;
    private static final int KIT_MENU_END_SLOT = 26;
    private static final int[] PASSIVE_PERK_MENU_ICON_SLOTS = {27, 28, 29, 30, 31, 32, 33, 34, 35};
    private static final int[] PASSIVE_PERK_MENU_STATE_SLOTS = {36, 37, 38, 39, 40, 41, 42, 43, 44};
    private static final int FISHING_TREASURE_ENCHANT_LEVEL = 30;
    private static final int KIT_PACKAGE_SLOTS = 54;
    private static final int KIT_PACKAGE_PREVIEW_SLOTS = 8;
    private static final int SHOP_INVENTORY_SLOTS = 54;
    private static final int SHOP_PAGE_SIZE = 45;
    private static final int SHOP_PREVIOUS_SLOT = 45;
    private static final int SHOP_PAGE_SLOT = 49;
    private static final int SHOP_NEXT_SLOT = 53;
    private static final int WORKS_INVENTORY_SLOTS = 54;
    private static final int WORKS_PAGE_SIZE = 45;
    private static final int WORKS_PREVIOUS_SLOT = 45;
    private static final int WORKS_BACK_SLOT = 49;
    private static final int WORKS_NEXT_SLOT = 53;
    private static final int WORK_PREVIEW_MAX_FAKE_BLOCKS = 1200;
    private static final long WORK_PREVIEW_REFRESH_TICKS = 10L;
    private static final int BUNDLE_FULL_UNITS = 64;
    private static final List<String> ENCHANTED_BOOK_POOL = List.of(
            "PROTECTION",
            "FIRE_PROTECTION",
            "FEATHER_FALLING",
            "BLAST_PROTECTION",
            "PROJECTILE_PROTECTION",
            "RESPIRATION",
            "AQUA_AFFINITY",
            "THORNS",
            "DEPTH_STRIDER",
            "FROST_WALKER",
            "SHARPNESS",
            "SMITE",
            "BANE_OF_ARTHROPODS",
            "KNOCKBACK",
            "FIRE_ASPECT",
            "LOOTING",
            "SWEEPING_EDGE",
            "EFFICIENCY",
            "SILK_TOUCH",
            "UNBREAKING",
            "FORTUNE",
            "POWER",
            "PUNCH",
            "FLAME",
            "INFINITY",
            "LUCK_OF_THE_SEA",
            "LURE",
            "LOYALTY",
            "IMPALING",
            "RIPTIDE",
            "CHANNELING",
            "MULTISHOT",
            "QUICK_CHARGE",
            "PIERCING",
            "DENSITY",
            "BREACH",
            "WIND_BURST",
            "MENDING",
            "SOUL_SPEED",
            "SWIFT_SNEAK",
            "LUNGE"
    );

    private final JavaPlugin plugin;
    private final GuildRepository repository;
    private final AsyncGuildRepository asyncRepository;
    private final GuildStorageCoordinator storageCoordinator;
    private final MessageService messages;
    private final Clock clock;
    private final Random random = new Random();
    private final Map<UUID, PlayerGuildState> stateCache = new HashMap<>();
    private final Map<UUID, List<ActiveAssignment>> assignmentCache = new HashMap<>();
    private final Map<UUID, Map<String, Instant>> kitCooldownCache = new HashMap<>();
    private final Map<UUID, AssignmentStreak> assignmentStreakCache = new HashMap<>();
    private final Map<UUID, Boolean> taskScoreboardPreferenceCache = new HashMap<>();
    private final Map<UUID, Boolean> guildPrefixPreferenceCache = new HashMap<>();
    private final Map<UUID, Boolean> passivePerksPreferenceCache = new HashMap<>();
    private final Map<UUID, Map<String, Boolean>> passivePerkPreferenceCache = new HashMap<>();
    private final Map<UUID, Component> guildIdentityPrefixCache = new ConcurrentHashMap<>();
    private final Map<UUID, Component> guildIdentityTabBaseCache = new ConcurrentHashMap<>();
    private final Map<UUID, Component> guildIdentityTabNameCache = new ConcurrentHashMap<>();
    private final Map<UUID, GuildWorkPlacementSession> workPlacementSessions = new HashMap<>();
    private final Map<String, List<GuildWorkPlacement>> workPlacementCache = new HashMap<>();
    private final NamespacedKey kitItemKey;
    private final NamespacedKey kitItemOwnerKey;
    private final NamespacedKey kitItemNameKey;
    private final NamespacedKey kitPackageKey;
    private final NamespacedKey kitPackageContentsKey;
    private final NamespacedKey kitPackageGuildKey;
    private final NamespacedKey kitPackageKitKey;
    private final NamespacedKey kitPackagePreviewItemKey;
    private final NamespacedKey kitPackagePreviewOwnerKey;
    private final NamespacedKey kitPackagePreviewPackageKey;
    private final NamespacedKey kitPackageUnpackJournalKey;
    private final NamespacedKey paidMembershipOperationKey;
    private final NamespacedKey assignmentTurnInOperationsKey;
    private final NamespacedKey atomicBenefitSequenceKey;
    private final PlayerHydrationGate hydrationGate = new PlayerHydrationGate();
    private final Set<UUID> paidMembershipQuarantined = new HashSet<>();
    private final Set<UUID> assignmentTurnInQuarantined = new HashSet<>();
    private final Set<UUID> atomicBenefitQuarantined = new HashSet<>();
    private final Set<UUID> kitPackageUnpackQuarantined = new HashSet<>();
    private final Map<UUID, List<PlayerDataWaiter>> hydrationWaiters = new HashMap<>();
    private final Set<UUID> assignmentRefreshInProgress = new HashSet<>();
    private final Set<NoOpenAssignment> loggedNoOpenAssignments = new HashSet<>();
    private final Set<UUID> preferenceMutationInProgress = new HashSet<>();
    private final Set<UUID> trustedStockOperationsInProgress = new HashSet<>();
    private final PlayerMutationGate membershipMutationGate = new PlayerMutationGate();
    private final AssignmentProgressBuffer assignmentProgressBuffer = new AssignmentProgressBuffer();
    private final Map<UUID, PendingAssignmentProgressRecovery>
            pendingAssignmentProgressRecoveries = new HashMap<>();
    private final Map<UUID, UUID> provisionalPaidMembershipOperations = new HashMap<>();
    private final Map<UUID, Set<UUID>> provisionalAssignmentTurnInOperations = new HashMap<>();
    private final Map<UUID, UUID> provisionalKitPackageUnpackOperations = new HashMap<>();
    private final Map<UUID, Long> verifiedAtomicBenefitWatermarks = new HashMap<>();
    private final FreshJoinHydrationRequirement freshJoinHydrationRequirement =
            new FreshJoinHydrationRequirement();
    private final TaskScoreboardService taskScoreboards;
    private final MainThreadHandoff mainThread;
    private GuildCatalog catalog;
    private GuildEconomy economy;
    private GuildWorkSchematicService guildWorkSchematicService = GuildWorkSchematicService.DISABLED;

    public GuildService(GuildRepository repository, MessageService messages, Clock clock) {
        this(null, repository, null, messages, clock);
    }

    public GuildService(JavaPlugin plugin, GuildRepository repository, AsyncGuildRepository asyncRepository, MessageService messages, Clock clock) {
        this(plugin, repository, asyncRepository, MainThreadHandoff.forPlugin(plugin), messages, clock);
    }

    public GuildService(
            JavaPlugin plugin,
            GuildRepository repository,
            AsyncGuildRepository asyncRepository,
            MainThreadHandoff mainThread,
            MessageService messages,
            Clock clock
    ) {
        this.plugin = plugin;
        this.repository = repository;
        this.asyncRepository = asyncRepository;
        this.mainThread = mainThread;
        this.storageCoordinator = new GuildStorageCoordinator(plugin, repository, asyncRepository, mainThread);
        this.messages = messages;
        this.clock = clock;
        this.taskScoreboards = plugin == null ? null : new TaskScoreboardService(plugin, clock);
        this.kitItemKey = plugin == null ? null : new NamespacedKey(plugin, "kit_item");
        this.kitItemOwnerKey = plugin == null ? null : new NamespacedKey(plugin, "kit_item_owner");
        this.kitItemNameKey = plugin == null ? null : new NamespacedKey(plugin, "kit_item_name");
        this.kitPackageKey = plugin == null ? null : new NamespacedKey(plugin, "kit_package");
        this.kitPackageContentsKey = plugin == null ? null : new NamespacedKey(plugin, "kit_package_contents");
        this.kitPackageGuildKey = plugin == null ? null : new NamespacedKey(plugin, "kit_package_guild");
        this.kitPackageKitKey = plugin == null ? null : new NamespacedKey(plugin, "kit_package_kit");
        this.kitPackagePreviewItemKey = plugin == null ? null : new NamespacedKey(plugin, "kit_package_preview_item");
        this.kitPackagePreviewOwnerKey = plugin == null ? null : new NamespacedKey(plugin, "kit_package_preview_owner");
        this.kitPackagePreviewPackageKey = plugin == null ? null : new NamespacedKey(plugin, "kit_package_preview_package");
        this.kitPackageUnpackJournalKey = plugin == null
                ? null
                : new NamespacedKey(plugin, "kit_package_unpack_journal");
        this.paidMembershipOperationKey = plugin == null ? null : new NamespacedKey(plugin, "paid_membership_operation");
        this.assignmentTurnInOperationsKey = plugin == null
                ? null
                : new NamespacedKey(plugin, "assignment_turnin_operations");
        this.atomicBenefitSequenceKey = plugin == null
                ? null
                : new NamespacedKey(plugin, "atomic_benefit_sequence");
    }

    public void setCatalog(GuildCatalog catalog) {
        this.catalog = catalog;
        loggedNoOpenAssignments.clear();
        workPlacementCache.clear();
        if (taskScoreboards != null) {
            taskScoreboards.setCatalog(catalog);
        }
        if (plugin != null) {
            Bukkit.getOnlinePlayers().forEach(this::updateGuildIdentityDisplay);
        }
    }

    /**
     * Sets where shop prices come from and where sales are reported. Until it is set the shop sells
     * nothing.
     *
     * @param economy Guilds' reader of EpicAI-Core's economy
     */
    public void setEconomy(GuildEconomy economy) {
        this.economy = economy;
    }

    private Optional<ShopPricing> shopPricing() {
        GuildEconomy current = economy;
        return current == null ? Optional.empty() : current.shopPricing(catalog.shopCurrency());
    }

    /**
     * Tells EpicAI-Core's economy of a committed shop purchase, so that it counts as a player's trade
     * when Core's price movement is on. Called on the server thread wherever a shop receipt commits,
     * the recovery paths included; Core counts a receipt's operation id once however often it is
     * reported. Any other receipt is ignored, and a failure is logged by {@link GuildEconomy} and
     * never undoes the purchase.
     *
     * @param receipt the committed receipt
     */
    private void reportShopSale(AtomicBenefitReceipt receipt) {
        GuildEconomy current = economy;
        if (current == null || receipt == null || !receipt.shopOperation()
                || receipt.shopCurrency() == null || receipt.shopQuantity() <= 0 || receipt.shopPrice() <= 0) {
            return;
        }
        try {
            current.reportSale(
                    receipt.operationId(),
                    receipt.playerId(),
                    Material.valueOf(receipt.shopCurrency()),
                    receipt.shopPrice(),
                    Material.valueOf(receipt.subject()),
                    receipt.kind() == AtomicBenefitReceipt.Kind.SHOP_POTION_PURCHASE && receipt.variant() != null
                            ? PotionType.valueOf(receipt.variant())
                            : null,
                    receipt.shopQuantity(),
                    receipt.committedAt() == null ? now() : receipt.committedAt()
            );
        } catch (RuntimeException ex) {
            logFailure("report a guild shop sale to EpicAI-Core's economy", ex);
        }
    }

    private void sendShopClosed(Player player) {
        player.sendMessage(Component.text(
                "The guild shops are closed: what goods are worth cannot be read right now.",
                NamedTextColor.RED
        ));
    }

    public void setGuildWorkSchematicService(GuildWorkSchematicService guildWorkSchematicService) {
        this.guildWorkSchematicService = guildWorkSchematicService == null
                ? GuildWorkSchematicService.DISABLED
                : guildWorkSchematicService;
    }

    public GuildCatalog catalog() {
        return catalog;
    }

    public void startTaskScoreboards() {
        if (taskScoreboards != null) {
            taskScoreboards.start(this);
        }
    }

    public void stopTaskScoreboards() {
        if (taskScoreboards != null) {
            taskScoreboards.stop();
        }
    }

    public void clearGuildIdentityDisplays() {
        if (plugin != null) {
            Bukkit.getOnlinePlayers().forEach(this::clearGuildIdentityDisplay);
        }
        guildIdentityPrefixCache.clear();
        guildIdentityTabBaseCache.clear();
        guildIdentityTabNameCache.clear();
    }

    public PlayerGuildState state(Player player) {
        if (asyncMode()) {
            PlayerGuildState cached = stateCache.get(player.getUniqueId());
            if (cached != null) {
                return cached;
            }
            warmPlayer(player);
            return new PlayerGuildState(player.getUniqueId(), player.getName(), null, 0, 1, null, now(), null);
        }
        return repository.getOrCreatePlayer(player.getUniqueId(), player.getName(), now());
    }

    public PlayerGuildState state(UUID playerUuid) {
        if (asyncMode()) {
            return stateCache.get(playerUuid);
        }
        return repository.findPlayer(playerUuid);
    }

    public PlayerGuildState cachedState(Player player) {
        return stateCache.get(player.getUniqueId());
    }

    public void warmPlayer(Player player) {
        warmPlayer(
                player,
                freshJoinHydrationRequirement.recoveryContext(player.getUniqueId())
        );
    }

    public void warmPlayerAfterJoin(Player player) {
        UUID playerUuid = player.getUniqueId();
        freshJoinHydrationRequirement.requireFreshJoin(playerUuid);
        clearPlayerCaches(playerUuid);
        provisionalPaidMembershipOperations.remove(playerUuid);
        provisionalAssignmentTurnInOperations.remove(playerUuid);
        provisionalKitPackageUnpackOperations.remove(playerUuid);
        verifiedAtomicBenefitWatermarks.remove(playerUuid);
        // Invalidate only the stale attempt. Existing waiters remain queued
        // for the replacement connection's authoritative fresh hydration.
        hydrationGate.forget(playerUuid);
        membershipMutationGate.runWhenIdle(
                playerUuid,
                () -> reserveFreshJoinHydration(player),
                failure -> failFreshJoinHydration(
                        player,
                        null,
                        "reserve deferred fresh-join hydration",
                        failure
                )
        );
    }

    private void reserveFreshJoinHydration(Player player) {
        UUID playerUuid = player.getUniqueId();
        UUID hydrationToken = hydrationGate.restartFreshJoin(playerUuid);
        try {
            if (asyncMode()) {
                // Reserve hydration before another mutation can begin, but let the
                // old mutation callback finish its current main-thread turn before
                // recovery reads a just-committed APPLIED receipt.
                mainThread.nextTurn(() -> runFreshJoinHydrationContinuation(player, hydrationToken));
                return;
            }
            runMain(() -> runFreshJoinHydrationContinuation(player, hydrationToken));
        } catch (RuntimeException ex) {
            failFreshJoinHydration(
                    player,
                    hydrationToken,
                    "schedule fresh-join hydration",
                    ex
            );
        }
    }

    private void runFreshJoinHydrationContinuation(Player player, UUID hydrationToken) {
        try {
            resumeFreshJoinHydration(player, hydrationToken);
        } catch (RuntimeException ex) {
            failFreshJoinHydration(
                    player,
                    hydrationToken,
                    "continue fresh-join hydration",
                    ex
            );
        }
    }

    private void resumeFreshJoinHydration(Player player, UUID hydrationToken) {
        UUID playerUuid = player.getUniqueId();
        if (!hydrationGate.owns(playerUuid, hydrationToken)) {
            finishHydration(playerUuid, hydrationToken);
            return;
        }
        if (!asyncMode()) {
            freshJoinHydrationRequirement.completeAuthoritativeHydration(playerUuid);
            finishHydration(playerUuid, hydrationToken);
            return;
        }
        if (!sameConnectedPlayer(player)) {
            finishHydration(playerUuid, hydrationToken);
            return;
        }
        // A stale mutation callback may have quarantined the disconnected
        // Player after this join was deferred. Fresh player data owns the next
        // recovery decision, so clear those old-session in-memory blocks here.
        paidMembershipQuarantined.remove(playerUuid);
        assignmentTurnInQuarantined.remove(playerUuid);
        atomicBenefitQuarantined.remove(playerUuid);
        kitPackageUnpackQuarantined.remove(playerUuid);
        // A completed mutation may have republished its old-session snapshot
        // before releasing the gate. Discard it and load one authoritative
        // fresh-join snapshot for the currently connected Player instance.
        clearPlayerCaches(playerUuid);
        provisionalPaidMembershipOperations.remove(playerUuid);
        provisionalAssignmentTurnInOperations.remove(playerUuid);
        provisionalKitPackageUnpackOperations.remove(playerUuid);
        verifiedAtomicBenefitWatermarks.remove(playerUuid);
        hydratePlayer(
                player,
                PaidMembershipRecoveryPolicy.Context.FRESH_JOIN,
                hydrationToken
        );
    }

    private void failFreshJoinHydration(
            Player player,
            UUID hydrationToken,
            String operation,
            RuntimeException failure
    ) {
        UUID playerUuid = player.getUniqueId();
        boolean owned = hydrationToken == null
                ? !hydrationGate.isActive(playerUuid) && sameConnectedPlayer(player)
                : hydrationGate.finish(playerUuid, hydrationToken);
        if (owned) {
            failHydrationWaiters(
                    playerUuid,
                    "storage_error",
                    "Could not start player guild state recovery."
            );
        }
        try {
            logFailure(operation, failure);
        } catch (RuntimeException ignored) {
            // Cleanup already released the token and waiters. Logging must not
            // strand the player if a plugin logger is shutting down too.
        }
    }

    private void warmPlayer(Player player, PaidMembershipRecoveryPolicy.Context recoveryContext) {
        UUID playerUuid = player.getUniqueId();
        boolean cacheReady = recoveryContext != PaidMembershipRecoveryPolicy.Context.FRESH_JOIN
                && stateCache.containsKey(playerUuid)
                && assignmentCache.containsKey(playerUuid)
                && kitCooldownCache.containsKey(playerUuid)
                && assignmentStreakCache.containsKey(playerUuid);
        if (!asyncMode()
                || cacheReady
                || pausedRecovery(playerUuid) != null
                || provisionalKitPackageUnpackOperations.containsKey(playerUuid)
                || membershipMutationGate.isActive(playerUuid)) {
            return;
        }
        UUID hydrationToken = hydrationGate.tryBegin(
                playerUuid,
                recoveryContext == PaidMembershipRecoveryPolicy.Context.FRESH_JOIN
        );
        if (hydrationToken == null) {
            return;
        }
        hydratePlayer(player, recoveryContext, hydrationToken);
    }

    private void hydratePlayer(
            Player player,
            PaidMembershipRecoveryPolicy.Context recoveryContext,
            UUID hydrationToken
    ) {
        UUID playerUuid = player.getUniqueId();
        String playerName = player.getName();
        recoverKitPackageUnpackBeforeHydration(player, recoveryContext, hydrationToken, () ->
                recoverPaidMembershipBeforeHydration(player, recoveryContext, hydrationToken, () ->
                        recoverAssignmentTurnInBeforeHydration(
                                player,
                                recoveryContext == PaidMembershipRecoveryPolicy.Context.FRESH_JOIN
                                        ? AssignmentTurnInRecoveryPolicy.Context.FRESH_JOIN
                                        : AssignmentTurnInRecoveryPolicy.Context.CURRENT_SESSION,
                                hydrationToken,
                                () -> recoverAtomicBenefitsBeforeHydration(
                                        player,
                                        recoveryContext == PaidMembershipRecoveryPolicy.Context.FRESH_JOIN
                                                ? AtomicBenefitRecoveryPolicy.Context.FRESH_JOIN
                                                : AtomicBenefitRecoveryPolicy.Context.CURRENT_SESSION,
                                        hydrationToken,
                () -> loadPlayerData(playerUuid, playerName, data -> {
                    if (!ownsHydration(player, hydrationToken)) {
                        return;
                    }
                    try {
                        cacheData(data);
                    } catch (RuntimeException ex) {
                        try {
                            clearPlayerCaches(playerUuid);
                        } catch (RuntimeException cleanupFailure) {
                            ex.addSuppressed(cleanupFailure);
                        }
                        finishHydration(playerUuid, hydrationToken);
                        failHydrationWaiters(
                                playerUuid,
                                "storage_error",
                                "Could not publish player guild state."
                        );
                        logFailure("publish hydrated player guild state", ex);
                        return;
                    }
                    freshJoinHydrationRequirement.completeAuthoritativeHydration(playerUuid);
                    finishHydration(playerUuid, hydrationToken);
                    try {
                        updateGuildIdentityDisplay(player);
                    } catch (RuntimeException ex) {
                        logFailure("refresh guild identity after player hydration", ex);
                    }
                    try {
                        refreshTaskScoreboard(player, true);
                    } catch (RuntimeException ex) {
                        logFailure("refresh scoreboard after player hydration", ex);
                    }
                    try {
                        replayAssignmentProgressAfterHydration(player);
                    } catch (RuntimeException ex) {
                        logFailure("replay Assignment progress after player hydration", ex);
                    }
                    List<PlayerDataWaiter> waiters = hydrationWaiters.remove(playerUuid);
                    notifyHydrationSuccess(waiters, data);
                }, () -> {
                    if (!hydrationGate.owns(playerUuid, hydrationToken)) {
                        return;
                    }
                    finishHydration(playerUuid, hydrationToken);
                    failHydrationWaiters(
                            playerUuid,
                            "storage_error",
                            "Could not load player guild state."
                    );
                })))));
    }

    public void warmOnlinePlayers() {
        Bukkit.getOnlinePlayers().forEach(this::warmPlayer);
    }

    private void recoverKitPackageUnpackBeforeHydration(
            Player player,
            PaidMembershipRecoveryPolicy.Context context,
            UUID hydrationToken,
            Runnable readyToHydrate
    ) {
        if (kitPackageUnpackJournalKey == null) {
            readyToHydrate.run();
            return;
        }
        KitPackageUnpackMarker marker = kitPackageUnpackMarker(player);
        CompletableFuture<KitPackageUnpackRecoveryLookup> future = supplyStorage(repo ->
                new KitPackageUnpackRecoveryLookup(
                        marker.operationId() == null
                                ? null
                                : repo.kitPackageUnpackReceipt(marker.operationId()),
                        repo.activeKitPackageUnpackReceipt(player.getUniqueId())
                ));
        future.whenComplete((lookup, throwable) -> runMain(() -> {
            if (!ownsHydration(player, hydrationToken)) {
                return;
            }
            if (throwable != null || lookup == null) {
                quarantineKitPackageUnpack(
                        player,
                        "could not load durable Kit-package unpack recovery state",
                        throwable
                );
                return;
            }

            KitPackageUnpackReceipt receipt;
            KitPackageUnpackRecoveryPolicy.MarkerObservation markerObservation;
            if (marker.malformed()) {
                receipt = lookup.activeReceipt();
                markerObservation = KitPackageUnpackRecoveryPolicy.MarkerObservation.MALFORMED;
            } else if (marker.present()) {
                KitPackageUnpackReceipt markerReceipt = lookup.markerReceipt();
                if (markerReceipt == null
                        || !markerReceipt.playerId().equals(player.getUniqueId())
                        || lookup.activeReceipt() != null
                        && !lookup.activeReceipt().operationId().equals(marker.operationId())) {
                    quarantineKitPackageUnpack(
                            player,
                            "Kit-package marker does not match its durable receipt",
                            null
                    );
                    return;
                }
                receipt = markerReceipt;
                markerObservation = KitPackageUnpackRecoveryPolicy.MarkerObservation.MATCHING;
            } else {
                receipt = lookup.activeReceipt();
                markerObservation = KitPackageUnpackRecoveryPolicy.MarkerObservation.ABSENT;
            }
            if (receipt != null && !receipt.playerId().equals(player.getUniqueId())) {
                quarantineKitPackageUnpack(
                        player,
                        "Kit-package receipt belongs to another player",
                        null
                );
                return;
            }

            KitPackageUnpackSnapshots snapshots = null;
            KitPackageUnpackRecoveryPolicy.InventoryObservation inventoryObservation =
                    KitPackageUnpackRecoveryPolicy.InventoryObservation.OTHER;
            if (receipt != null && !receipt.terminal()
                    && markerObservation
                    == KitPackageUnpackRecoveryPolicy.MarkerObservation.ABSENT) {
                try {
                    snapshots = kitPackageUnpackSnapshots(receipt);
                    ItemStack[] current = player.getInventory().getStorageContents();
                    if (KitPackageUnpackJournal.sameContents(snapshots.original(), current)) {
                        inventoryObservation =
                                KitPackageUnpackRecoveryPolicy.InventoryObservation.ORIGINAL;
                    } else if (KitPackageUnpackJournal.sameContents(snapshots.planned(), current)) {
                        inventoryObservation =
                                KitPackageUnpackRecoveryPolicy.InventoryObservation.PLANNED;
                    }
                } catch (RuntimeException ex) {
                    quarantineKitPackageUnpack(
                            player,
                            "durable Kit-package inventory snapshots are invalid",
                            ex
                    );
                    return;
                }
            }

            KitPackageUnpackRecoveryPolicy.Action action =
                    KitPackageUnpackRecoveryPolicy.decide(
                            context == PaidMembershipRecoveryPolicy.Context.FRESH_JOIN
                                    ? KitPackageUnpackRecoveryPolicy.Context.FRESH_JOIN
                                    : KitPackageUnpackRecoveryPolicy.Context.CURRENT_SESSION,
                            markerObservation,
                            inventoryObservation,
                            receipt == null ? null : receipt.state()
                    );
            switch (action) {
                case LOAD -> {
                    provisionalKitPackageUnpackOperations.remove(player.getUniqueId());
                    readyToHydrate.run();
                }
                case QUARANTINE -> quarantineKitPackageUnpack(
                        player,
                        "Kit-package receipt, marker, and inventory require operator review",
                        null
                );
                case CLEAR_MARKER_AND_LOAD -> {
                    clearKitPackageUnpackMarker(player);
                    provisionalKitPackageUnpackOperations.remove(player.getUniqueId());
                    savePlayerDataBestEffort(
                            player, "persist terminal Kit-package marker cleanup");
                    readyToHydrate.run();
                }
                case CANCEL_AND_LOAD -> cancelRecoveredKitPackageUnpack(
                        player, receipt, hydrationToken, readyToHydrate);
                case MARK_APPLIED_SETTLE_CLEAR_MARKER_AND_LOAD ->
                        settleRecoveredKitPackageUnpack(
                                player, receipt, true, hydrationToken, readyToHydrate);
                case SETTLE_CLEAR_MARKER_AND_LOAD -> settleRecoveredKitPackageUnpack(
                        player, receipt, false, hydrationToken, readyToHydrate);
                case REAPPLY_PLANNED_AND_RETAIN -> retainRecoveredKitPackageUnpack(
                        player, receipt, snapshots, true, false, hydrationToken, readyToHydrate);
                case MARK_APPLIED_REMARK_AND_RETAIN -> retainRecoveredKitPackageUnpack(
                        player, receipt, snapshots, false, true, hydrationToken, readyToHydrate);
                case REMARK_AND_RETAIN -> retainRecoveredKitPackageUnpack(
                        player, receipt, snapshots, false, false, hydrationToken, readyToHydrate);
            }
        }));
    }

    private void cancelRecoveredKitPackageUnpack(
            Player player,
            KitPackageUnpackReceipt receipt,
            UUID hydrationToken,
            Runnable readyToHydrate
    ) {
        if (receipt == null) {
            quarantineKitPackageUnpack(player, "missing Kit-package receipt to cancel", null);
            return;
        }
        CompletableFuture<KitPackageUnpackReceipt> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.cancelKitPackageUnpackReceipt(
                        receipt.operationId(), now())));
        completeKitPackageUnpackRecoveryStep(
                future,
                player,
                hydrationToken,
                receipt.operationId(),
                KitPackageUnpackReceipt.State.CANCELLED,
                "could not cancel unapplied Kit-package receipt",
                cancelled -> {
                    if (cancelled == null
                            || cancelled.state() != KitPackageUnpackReceipt.State.CANCELLED) {
                        quarantineKitPackageUnpack(
                                player, "Kit-package cancellation returned an invalid state", null);
                        return;
                    }
                    provisionalKitPackageUnpackOperations.remove(player.getUniqueId());
                    continueHydrationIfOwned(player, hydrationToken, readyToHydrate);
                }
        );
    }

    private void settleRecoveredKitPackageUnpack(
            Player player,
            KitPackageUnpackReceipt receipt,
            boolean markApplied,
            UUID hydrationToken,
            Runnable readyToHydrate
    ) {
        if (receipt == null) {
            quarantineKitPackageUnpack(player, "missing Kit-package receipt to settle", null);
            return;
        }
        Instant transitionAt = now();
        CompletableFuture<KitPackageUnpackReceipt> future = supplyStorage(repo ->
                retryStorageBoundary(() -> {
                    if (markApplied) {
                        repo.markKitPackageUnpackReceiptApplied(
                                receipt.operationId(), transitionAt);
                    }
                    return repo.settleKitPackageUnpackReceipt(
                            receipt.operationId(), transitionAt);
                }));
        completeKitPackageUnpackRecoveryStep(
                future,
                player,
                hydrationToken,
                receipt.operationId(),
                KitPackageUnpackReceipt.State.SETTLED,
                "could not settle recovered Kit-package receipt",
                settled -> {
                    if (settled == null
                            || settled.state() != KitPackageUnpackReceipt.State.SETTLED) {
                        quarantineKitPackageUnpack(
                                player, "Kit-package settlement returned an invalid state", null);
                        return;
                    }
                    clearKitPackageUnpackMarker(player);
                    provisionalKitPackageUnpackOperations.remove(player.getUniqueId());
                    savePlayerDataBestEffort(
                            player, "persist settled Kit-package marker cleanup");
                    continueHydrationIfOwned(player, hydrationToken, readyToHydrate);
                }
        );
    }

    private void retainRecoveredKitPackageUnpack(
            Player player,
            KitPackageUnpackReceipt receipt,
            KitPackageUnpackSnapshots snapshots,
            boolean applyPlanned,
            boolean markApplied,
            UUID hydrationToken,
            Runnable readyToHydrate
    ) {
        if (receipt == null || snapshots == null) {
            quarantineKitPackageUnpack(player, "missing Kit-package recovery snapshots", null);
            return;
        }
        RuntimeException writeFailure = null;
        try {
            setKitPackageUnpackMarker(player, receipt.operationId());
            if (applyPlanned) {
                try {
                    player.getInventory().setStorageContents(snapshots.planned());
                } catch (RuntimeException ex) {
                    writeFailure = ex;
                }
            }
            if (!KitPackageUnpackJournal.sameContents(
                    snapshots.planned(), player.getInventory().getStorageContents())) {
                if (writeFailure != null) {
                    throw writeFailure;
                }
                throw new IllegalStateException(
                        "recovered Kit-package inventory did not reach the exact planned snapshot");
            }
        } catch (RuntimeException ex) {
            quarantineKitPackageUnpack(
                    player, "could not restore exact Kit-package inventory and marker", ex);
            return;
        }

        CompletableFuture<KitPackageUnpackReceipt> future = supplyStorage(repo ->
                retryStorageBoundary(() -> markApplied
                        ? repo.markKitPackageUnpackReceiptApplied(receipt.operationId(), now())
                        : repo.kitPackageUnpackReceipt(receipt.operationId())));
        RuntimeException finalWriteFailure = writeFailure;
        completeKitPackageUnpackRecoveryStep(
                future,
                player,
                hydrationToken,
                receipt.operationId(),
                KitPackageUnpackReceipt.State.APPLIED,
                "could not retain recovered Kit-package receipt",
                applied -> {
                    if (applied == null
                            || applied.state() != KitPackageUnpackReceipt.State.APPLIED) {
                        quarantineKitPackageUnpack(
                                player, "retained Kit-package receipt is not APPLIED", null);
                        return;
                    }
                    try {
                        player.saveData();
                    } catch (RuntimeException ex) {
                        quarantineKitPackageUnpack(
                                player, "could not persist recovered Kit-package player data", ex);
                        return;
                    }
                    provisionalKitPackageUnpackOperations.put(
                            player.getUniqueId(), applied.operationId());
                    if (finalWriteFailure != null) {
                        logFailure(
                                "Kit-package recovery write threw after exact application",
                                finalWriteFailure
                        );
                    }
                    continueHydrationIfOwned(player, hydrationToken, readyToHydrate);
                }
        );
    }

    private void completeKitPackageUnpackRecoveryStep(
            CompletableFuture<KitPackageUnpackReceipt> future,
            Player player,
            UUID hydrationToken,
            UUID operationId,
            KitPackageUnpackReceipt.State expectedState,
            String failureMessage,
            Consumer<KitPackageUnpackReceipt> success
    ) {
        future.whenComplete((result, throwable) -> runMain(() -> {
            if (!ownsHydration(player, hydrationToken)) {
                return;
            }
            if (throwable != null) {
                CompletableFuture<KitPackageUnpackReceipt> lookupFuture = supplyStorage(repo ->
                        repo.kitPackageUnpackReceipt(operationId));
                lookupFuture.whenComplete((stored, lookupThrowable) -> runMain(() -> {
                    if (!ownsHydration(player, hydrationToken)) {
                        return;
                    }
                    if (lookupThrowable == null && stored != null
                            && stored.state() == expectedState) {
                        logFailure("reconciled lost Kit-package transition acknowledgement", throwable);
                        success.accept(stored);
                        return;
                    }
                    Throwable failure = lookupThrowable == null ? throwable : lookupThrowable;
                    if (lookupThrowable != null && lookupThrowable != throwable) {
                        lookupThrowable.addSuppressed(throwable);
                    }
                    quarantineKitPackageUnpack(player, failureMessage, failure);
                }));
                return;
            }
            success.accept(result);
        }));
    }

    private void recoverPaidMembershipBeforeHydration(
            Player player,
            PaidMembershipRecoveryPolicy.Context context,
            UUID hydrationToken,
            Runnable readyToHydrate
    ) {
        PaidMembershipMarker marker = paidMembershipMarker(player);
        if (marker.malformed()) {
            quarantinePaidMembership(player, "paid-membership marker is malformed", null);
            return;
        }
        UUID playerUuid = player.getUniqueId();
        CompletableFuture<PaidMembershipRecoveryLookup> future = supplyStorage(repo -> {
            PaidMembershipReceipt markerReceipt = marker.operationId() == null
                    ? null
                    : repo.paidMembershipReceipt(marker.operationId());
            PaidMembershipReceipt unsettled = repo.unsettledPaidMembershipReceipt(playerUuid);
            return new PaidMembershipRecoveryLookup(markerReceipt, unsettled);
        });
        future.whenComplete((lookup, throwable) -> runMain(() -> {
            if (!ownsHydration(player, hydrationToken)) {
                return;
            }
            if (throwable != null) {
                quarantinePaidMembership(player, "could not load paid-membership recovery state", throwable);
                return;
            }
            PaidMembershipReceiptMatch match = matchedPaidMembershipReceipt(player, marker, lookup);
            if (!match.valid()) {
                quarantinePaidMembership(player, "paid-membership marker and receipt do not match", null);
                return;
            }
            PaidMembershipReceipt receipt = match.receipt();
            PaidMembershipRecoveryPolicy.Context effectiveContext =
                    hydrationGate.freshJoinRequested(player.getUniqueId(), hydrationToken)
                            ? PaidMembershipRecoveryPolicy.Context.FRESH_JOIN
                            : context;
            PaidMembershipRecoveryPolicy.Action action = PaidMembershipRecoveryPolicy.decide(
                    effectiveContext,
                    marker.present(),
                    receipt == null ? null : receipt.state()
            );
            switch (action) {
                case LOAD -> readyToHydrate.run();
                case QUARANTINE -> quarantinePaidMembership(
                        player, "paid-membership state requires operator review", null);
                case CANCEL_AND_LOAD -> cancelPreparedPaidMembershipReceipt(
                        player,
                        receipt.operationId(),
                        () -> continueHydrationIfOwned(player, hydrationToken, readyToHydrate)
                );
                case REDEBIT_AND_RESUME -> reapplyRecoveredPaidMembershipDebit(
                        player, receipt, hydrationToken, readyToHydrate);
                case FINALIZE_SETTLE_LOAD -> resumeRecoveredPaidMembership(
                        player, receipt.operationId(), true, hydrationToken, readyToHydrate);
                case FINALIZE_PROVISIONAL_LOAD -> resumeRecoveredPaidMembership(
                        player, receipt.operationId(), false, hydrationToken, readyToHydrate);
                case SETTLE_LOAD -> settleRecoveredPaidMembership(
                        player, receipt.operationId(), hydrationToken, readyToHydrate);
                case LOAD_PROVISIONAL -> {
                    provisionalPaidMembershipOperations.put(player.getUniqueId(), receipt.operationId());
                    readyToHydrate.run();
                }
                case CLEAR_MARKER_LOAD -> {
                    provisionalPaidMembershipOperations.remove(player.getUniqueId());
                    clearPaidMembershipMarkerAndSave(player);
                    readyToHydrate.run();
                }
            }
        }));
    }

    private void recoverAssignmentTurnInBeforeHydration(
            Player player,
            AssignmentTurnInRecoveryPolicy.Context context,
            UUID hydrationToken,
            Runnable readyToHydrate
    ) {
        AssignmentTurnInMarker marker = assignmentTurnInMarker(player);
        if (marker.malformed()) {
            quarantineAssignmentTurnIn(player, "assignment turn-in marker journal is malformed", null);
            return;
        }
        UUID playerUuid = player.getUniqueId();
        CompletableFuture<AssignmentTurnInRecoveryLookup> future = supplyStorage(repo -> {
            Map<UUID, AssignmentTurnInReceipt> receipts = new LinkedHashMap<>();
            for (AssignmentTurnInReceipt receipt : repo.unsettledAssignmentTurnInReceipts(playerUuid)) {
                receipts.put(receipt.operationId(), receipt);
            }
            for (UUID operationId : marker.operationIds()) {
                AssignmentTurnInReceipt receipt = repo.assignmentTurnInReceipt(operationId);
                if (receipt == null || !receipt.mutation().playerUuid().equals(playerUuid)) {
                    throw new IllegalStateException("assignment marker does not match a receipt for this player");
                }
                receipts.putIfAbsent(operationId, receipt);
            }
            List<AssignmentTurnInReceipt> ordered = receipts.values().stream()
                    .sorted(Comparator
                            .comparingInt((AssignmentTurnInReceipt receipt) ->
                                    receipt.state() == AssignmentTurnInReceipt.State.COMMITTED ? 1 : 0)
                            .thenComparing(AssignmentTurnInReceipt::preparedAt)
                            .thenComparing(receipt -> receipt.operationId().toString()))
                    .toList();
            if (ordered.stream().anyMatch(receipt -> !receipt.mutation().playerUuid().equals(playerUuid))) {
                throw new IllegalStateException("assignment receipt belongs to another player");
            }
            return new AssignmentTurnInRecoveryLookup(ordered, marker.operationIds());
        });
        future.whenComplete((lookup, throwable) -> runMain(() -> {
            if (!ownsHydration(player, hydrationToken)) {
                return;
            }
            if (throwable != null) {
                quarantineAssignmentTurnIn(player, "could not load assignment turn-in recovery state", throwable);
                return;
            }
            AssignmentTurnInRecoveryPolicy.Context effectiveContext =
                    hydrationGate.freshJoinRequested(playerUuid, hydrationToken)
                            ? AssignmentTurnInRecoveryPolicy.Context.FRESH_JOIN
                            : context;
            reconcileAssignmentTurnInReceipt(
                    player,
                    effectiveContext,
                    hydrationToken,
                    lookup.receipts(),
                    0,
                    new LinkedHashSet<>(lookup.markerOperationIds()),
                    new LinkedHashSet<>(),
                    readyToHydrate
            );
        }));
    }

    private void reconcileAssignmentTurnInReceipt(
            Player player,
            AssignmentTurnInRecoveryPolicy.Context context,
            UUID hydrationToken,
            List<AssignmentTurnInReceipt> receipts,
            int index,
            Set<UUID> markerOperationIds,
            Set<UUID> provisionalOperationIds,
            Runnable readyToHydrate
    ) {
        if (!ownsHydration(player, hydrationToken)) {
            return;
        }
        if (index >= receipts.size()) {
            try {
                setAssignmentTurnInMarker(player, markerOperationIds);
            } catch (RuntimeException ex) {
                quarantineAssignmentTurnIn(player, "could not persist the assignment marker journal", ex);
                return;
            }
            UUID playerUuid = player.getUniqueId();
            if (provisionalOperationIds.isEmpty()) {
                provisionalAssignmentTurnInOperations.remove(playerUuid);
            } else {
                provisionalAssignmentTurnInOperations.put(playerUuid, Set.copyOf(provisionalOperationIds));
            }
            savePlayerDataBestEffort(player, "persist assignment turn-in recovery journal");
            readyToHydrate.run();
            return;
        }

        AssignmentTurnInReceipt receipt = receipts.get(index);
        UUID operationId = receipt.operationId();
        boolean markerPresent = markerOperationIds.contains(operationId);
        AssignmentTurnInRecoveryPolicy.Action action = AssignmentTurnInRecoveryPolicy.decide(
                context, markerPresent, receipt.state());
        switch (action) {
            case LOAD -> reconcileAssignmentTurnInReceipt(
                    player, context, hydrationToken, receipts, index + 1,
                    markerOperationIds, provisionalOperationIds, readyToHydrate);
            case CLEAR_MARKER_LOAD -> {
                markerOperationIds.remove(operationId);
                reconcileAssignmentTurnInReceipt(
                        player, context, hydrationToken, receipts, index + 1,
                        markerOperationIds, provisionalOperationIds, readyToHydrate);
            }
            case LOAD_PROVISIONAL -> {
                provisionalOperationIds.add(operationId);
                reconcileAssignmentTurnInReceipt(
                        player, context, hydrationToken, receipts, index + 1,
                        markerOperationIds, provisionalOperationIds, readyToHydrate);
            }
            case CANCEL_AND_LOAD -> completeAssignmentTurnInRecoveryStep(
                    supplyStorage(repo -> retryStorageBoundary(() ->
                            repo.cancelAssignmentTurnInReceipt(operationId, now()))),
                    player,
                    hydrationToken,
                    "could not cancel an untouched assignment turn-in receipt",
                    ignored -> reconcileAssignmentTurnInReceipt(
                            player, context, hydrationToken, receipts, index + 1,
                            markerOperationIds, provisionalOperationIds, readyToHydrate)
            );
            case SETTLE_LOAD -> completeAssignmentTurnInRecoveryStep(
                    supplyStorage(repo -> retryStorageBoundary(() ->
                            repo.settleAssignmentTurnInReceipt(operationId, now()))),
                    player,
                    hydrationToken,
                    "could not settle a committed assignment turn-in receipt",
                    ignored -> {
                        markerOperationIds.remove(operationId);
                        reconcileAssignmentTurnInReceipt(
                                player, context, hydrationToken, receipts, index + 1,
                                markerOperationIds, provisionalOperationIds, readyToHydrate);
                    }
            );
            case FINALIZE_SETTLE_LOAD -> completeAssignmentTurnInRecoveryStep(
                    supplyStorage(repo -> {
                        AssignmentTurnInReceiptFinalizationResult result = retryStorageBoundary(() ->
                                repo.finalizeAssignmentTurnInReceipt(operationId, now()));
                        if (!result.committed()) {
                            throw new IllegalStateException("assignment recovery did not commit: " + result.outcome());
                        }
                        return retryStorageBoundary(() ->
                                repo.settleAssignmentTurnInReceipt(operationId, now()));
                    }),
                    player,
                    hydrationToken,
                    "could not finalize and settle an assignment turn-in receipt",
                    ignored -> {
                        markerOperationIds.remove(operationId);
                        reconcileAssignmentTurnInReceipt(
                                player, context, hydrationToken, receipts, index + 1,
                                markerOperationIds, provisionalOperationIds, readyToHydrate);
                    }
            );
            case FINALIZE_PROVISIONAL_LOAD -> completeAssignmentTurnInRecoveryStep(
                    supplyStorage(repo -> {
                        AssignmentTurnInReceiptFinalizationResult result = retryStorageBoundary(() ->
                                repo.finalizeAssignmentTurnInReceipt(operationId, now()));
                        if (!result.committed()) {
                            throw new IllegalStateException("assignment recovery did not commit: " + result.outcome());
                        }
                        return result.receipt();
                    }),
                    player,
                    hydrationToken,
                    "could not finalize an assignment turn-in receipt",
                    ignored -> {
                        provisionalOperationIds.add(operationId);
                        reconcileAssignmentTurnInReceipt(
                                player, context, hydrationToken, receipts, index + 1,
                                markerOperationIds, provisionalOperationIds, readyToHydrate);
                    }
            );
            case REDEBIT_AND_RESUME -> reapplyRecoveredAssignmentTurnInDebit(
                    player,
                    receipt,
                    hydrationToken,
                    () -> {
                        markerOperationIds.add(operationId);
                        provisionalOperationIds.add(operationId);
                        reconcileAssignmentTurnInReceipt(
                                player, context, hydrationToken, receipts, index + 1,
                                markerOperationIds, provisionalOperationIds, readyToHydrate);
                    }
            );
            case QUARANTINE -> quarantineAssignmentTurnIn(
                    player, "assignment turn-in state requires operator review", null);
        }
    }

    private void recoverAtomicBenefitsBeforeHydration(
            Player player,
            AtomicBenefitRecoveryPolicy.Context context,
            UUID hydrationToken,
            Runnable readyToHydrate
    ) {
        AtomicBenefitMarker marker = atomicBenefitMarker(player);
        if (marker.malformed()) {
            quarantineAtomicBenefit(player, "atomic benefit sequence marker is malformed", null);
            return;
        }
        UUID playerUuid = player.getUniqueId();
        CompletableFuture<AtomicBenefitRecoveryLookup> future = supplyStorage(repo -> {
            long repositoryWatermark = repo.atomicBenefitReceiptWatermark(playerUuid);
            if (marker.sequenceOrZero() > repositoryWatermark) {
                throw new IllegalStateException("atomic benefit marker is ahead of SQLite receipt history");
            }
            List<AtomicBenefitReceipt> receipts = repo.unsettledAtomicBenefitReceipts(playerUuid).stream()
                    .sorted(Comparator.comparingLong(AtomicBenefitReceipt::playerSequence))
                    .toList();
            if (receipts.stream().anyMatch(receipt -> !receipt.playerId().equals(playerUuid))) {
                throw new IllegalStateException("atomic benefit receipt belongs to another player");
            }
            return new AtomicBenefitRecoveryLookup(receipts, marker.sequenceOrZero());
        });
        future.whenComplete((lookup, throwable) -> runMain(() -> {
            if (!ownsHydration(player, hydrationToken)) {
                return;
            }
            if (throwable != null) {
                quarantineAtomicBenefit(player, "could not load atomic benefit recovery state", throwable);
                return;
            }
            AtomicBenefitRecoveryPolicy.Context effectiveContext =
                    hydrationGate.freshJoinRequested(playerUuid, hydrationToken)
                            ? AtomicBenefitRecoveryPolicy.Context.FRESH_JOIN
                            : context;
            reconcileAtomicBenefitReceipt(
                    player,
                    effectiveContext,
                    hydrationToken,
                    lookup.receipts(),
                    0,
                    lookup.persistedWatermark(),
                    readyToHydrate
            );
        }));
    }

    private void reconcileAtomicBenefitReceipt(
            Player player,
            AtomicBenefitRecoveryPolicy.Context context,
            UUID hydrationToken,
            List<AtomicBenefitReceipt> receipts,
            int index,
            long persistedWatermark,
            Runnable readyToHydrate
    ) {
        if (!ownsHydration(player, hydrationToken)) {
            return;
        }
        if (index >= receipts.size()) {
            AtomicBenefitMarker marker = atomicBenefitMarker(player);
            if (marker.malformed()) {
                quarantineAtomicBenefit(player, "atomic benefit marker changed during recovery", null);
                return;
            }
            verifiedAtomicBenefitWatermarks.put(player.getUniqueId(), marker.sequenceOrZero());
            savePlayerDataBestEffort(player, "persist atomic benefit recovery watermark");
            readyToHydrate.run();
            return;
        }

        AtomicBenefitReceipt receipt = receipts.get(index);
        AtomicBenefitRecoveryPolicy.Action action = AtomicBenefitRecoveryPolicy.decide(
                context,
                persistedWatermark,
                receipt
        );
        Runnable next = () -> reconcileAtomicBenefitReceipt(
                player,
                context,
                hydrationToken,
                receipts,
                index + 1,
                persistedWatermark,
                readyToHydrate
        );
        switch (action) {
            case LOAD, LOAD_PROVISIONAL -> next.run();
            case CANCEL_AND_LOAD -> completeAtomicBenefitRecoveryStep(
                    supplyStorage(repo -> retryStorageBoundary(() ->
                            repo.cancelAtomicBenefitReceipt(receipt.operationId(), now()))),
                    player,
                    hydrationToken,
                    "could not cancel an untouched atomic benefit receipt",
                    ignored -> next.run()
            );
            case SETTLE_LOAD -> completeAtomicBenefitRecoveryStep(
                    supplyStorage(repo -> retryStorageBoundary(() ->
                            repo.settleAtomicBenefitReceipt(receipt.operationId(), now()))),
                    player,
                    hydrationToken,
                    "could not settle an atomic benefit receipt",
                    ignored -> next.run()
            );
            case FINALIZE_SETTLE_LOAD -> completeAtomicBenefitRecoveryStep(
                    supplyStorage(repo -> {
                        AtomicBenefitReceiptCommitResult result = retryStorageBoundary(() ->
                                repo.commitAtomicBenefitReceipt(receipt.operationId(), now()));
                        if (!result.committed()) {
                            throw new IllegalStateException(
                                    "atomic benefit recovery did not commit: " + result.outcome());
                        }
                        retryStorageBoundary(() ->
                                repo.settleAtomicBenefitReceipt(receipt.operationId(), now()));
                        return result.receipt();
                    }),
                    player,
                    hydrationToken,
                    "could not finalize and settle an atomic benefit receipt",
                    committed -> {
                        reportShopSale(committed);
                        next.run();
                    }
            );
            case FINALIZE_PROVISIONAL_LOAD -> completeAtomicBenefitRecoveryStep(
                    supplyStorage(repo -> {
                        AtomicBenefitReceiptCommitResult result = retryStorageBoundary(() ->
                                repo.commitAtomicBenefitReceipt(receipt.operationId(), now()));
                        if (!result.committed()) {
                            throw new IllegalStateException(
                                    "atomic benefit recovery did not commit: " + result.outcome());
                        }
                        return result.receipt();
                    }),
                    player,
                    hydrationToken,
                    "could not finalize an atomic benefit receipt",
                    committed -> {
                        reportShopSale(committed);
                        next.run();
                    }
            );
            case REAPPLY_AND_RESUME -> reapplyRecoveredAtomicBenefit(
                    player,
                    receipt,
                    hydrationToken,
                    next
            );
            case QUARANTINE -> quarantineAtomicBenefit(
                    player,
                    "atomic benefit state requires operator review",
                    null
            );
        }
    }

    private void reapplyRecoveredAtomicBenefit(
            Player player,
            AtomicBenefitReceipt receipt,
            UUID hydrationToken,
            Runnable afterRecovered
    ) {
        CompletableFuture<AtomicBenefitReceipt> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.markAtomicBenefitReceiptRecovering(
                        receipt.operationId(), now())));
        future.whenComplete((recovering, throwable) -> runMain(() -> {
            if (!ownsHydration(player, hydrationToken)) {
                return;
            }
            if (throwable != null || recovering == null
                    || recovering.state() != AtomicBenefitReceipt.State.RECOVERING) {
                quarantineAtomicBenefit(
                        player,
                        "could not enter atomic benefit recovery",
                        throwable
                );
                return;
            }
            try {
                applyRecoveredAtomicBenefit(player, recovering);
            } catch (AtomicBenefitReapplyException ex) {
                if (!ex.safeToAbort()) {
                    quarantineAtomicBenefit(player, "could not reapply atomic benefit", ex);
                    return;
                }
                CompletableFuture<AtomicBenefitReceipt> abortFuture = supplyStorage(repo ->
                        retryStorageBoundary(() -> repo.abortAtomicBenefitRecovery(
                                receipt.operationId())));
                abortFuture.whenComplete((ignored, abortThrowable) -> runMain(() -> {
                    if (!ownsHydration(player, hydrationToken)) {
                        return;
                    }
                    if (abortThrowable != null) {
                        ex.addSuppressed(abortThrowable);
                    }
                    quarantineAtomicBenefit(
                            player,
                            abortThrowable == null
                                    ? "atomic benefit reapply preflight could not be satisfied"
                                    : "could not abort failed atomic benefit recovery",
                            ex
                    );
                }));
                return;
            } catch (RuntimeException ex) {
                quarantineAtomicBenefit(player, "could not reapply atomic benefit", ex);
                return;
            }
            CompletableFuture<AtomicBenefitReceipt> resumeFuture = supplyStorage(repo ->
                    retryStorageBoundary(() -> repo.completeAtomicBenefitRecovery(
                            receipt.operationId(), now())));
            resumeFuture.whenComplete((resumed, resumeThrowable) -> runMain(() -> {
                if (!ownsHydration(player, hydrationToken)) {
                    return;
                }
                if (resumeThrowable != null || resumed == null) {
                    quarantineAtomicBenefit(
                            player,
                            "could not confirm recovered atomic benefit",
                            resumeThrowable
                    );
                    return;
                }
                persistAtomicBenefitPlayerData(
                        player,
                        resumed,
                        "persist recovered atomic benefit",
                        () -> ownsHydration(player, hydrationToken),
                        persisted -> {
                            if (!ownsHydration(player, hydrationToken)) {
                                return;
                            }
                            CompletableFuture<AtomicBenefitReceipt> finish = supplyStorage(repo -> {
                                AtomicBenefitReceipt committed = persisted;
                                if (committed.state() == AtomicBenefitReceipt.State.APPLIED) {
                                    AtomicBenefitReceiptCommitResult result = retryStorageBoundary(() ->
                                            repo.commitAtomicBenefitReceipt(receipt.operationId(), now()));
                                    if (!result.committed()) {
                                        throw new IllegalStateException(
                                                "recovered atomic benefit did not commit: "
                                                        + result.outcome());
                                    }
                                    committed = result.receipt();
                                }
                                if (committed.state() != AtomicBenefitReceipt.State.COMMITTED
                                        && committed.state() != AtomicBenefitReceipt.State.SETTLED) {
                                    throw new IllegalStateException(
                                            "recovered atomic benefit did not resume a committed state");
                                }
                                // Keep a recovered COMMITTED receipt unsettled until a later
                                // fresh join proves the sequence marker survived player-data save.
                                return committed;
                            });
                            completeAtomicBenefitRecoveryStep(
                                    finish,
                                    player,
                                    hydrationToken,
                                    "could not finish atomic benefit recovery",
                                    committed -> {
                                        reportShopSale(committed);
                                        afterRecovered.run();
                                    }
                            );
                        },
                        saveThrowable -> {
                            if (ownsHydration(player, hydrationToken)) {
                                quarantineAtomicBenefit(
                                        player,
                                        "could not persist recovered atomic benefit player data",
                                        saveThrowable
                                );
                            }
                        }
                );
            }));
        }));
    }

    private void applyRecoveredAtomicBenefit(Player player, AtomicBenefitReceipt receipt) {
        switch (receipt.kind()) {
            case KIT_CLAIM -> {
                InventoryGrantPlanner.GrantPlan plan;
                try {
                    List<ItemStack> rewards = AtomicMutationPayloadCodec.decodeItemStacks(
                            receipt.payload());
                    plan = InventoryGrantPlanner.plan(
                            player.getInventory().getStorageContents(), rewards).orElseThrow(() ->
                            new IllegalStateException("recovered Kit rewards no longer fit"));
                } catch (RuntimeException ex) {
                    throw new AtomicBenefitReapplyException(
                            "recovered Kit grant failed before player state changed", true, ex);
                }
                AtomicBenefitPlayerHandoff.InventoryOutcome outcome =
                        AtomicBenefitPlayerHandoff.applyExactInventory(
                                player.getInventory()::getStorageContents,
                                contents -> {
                                    InventoryGrantPlanner.ApplicationResult result =
                                            plan.apply(contents);
                                    return result.applied()
                                            ? Optional.of(result.updatedContents())
                                            : Optional.empty();
                                },
                                () -> setAtomicBenefitMarker(
                                        player, receipt.playerSequence()),
                                player.getInventory()::setStorageContents
                        );
                if (outcome == AtomicBenefitPlayerHandoff.InventoryOutcome.DRIFTED) {
                    throw new AtomicBenefitReapplyException(
                            "inventory drifted during recovered Kit grant", true, null);
                }
            }
            case SHOP_MATERIAL_PURCHASE, SHOP_POTION_PURCHASE -> {
                InventoryExchangePlanner.ExchangePlan plan;
                try {
                    List<ItemStack> rewards = AtomicMutationPayloadCodec.decodeItemStacks(
                            receipt.payload());
                    Material currency = Material.matchMaterial(receipt.shopCurrency());
                    if (currency == null || currency.isAir()) {
                        throw new IllegalStateException("recovered Shop currency is invalid");
                    }
                    plan = InventoryExchangePlanner.plan(
                            player.getInventory().getStorageContents(),
                            currency,
                            receipt.shopPrice(),
                            rewards,
                            this::isEligibleShopCurrency
                    ).orElseThrow(() -> new IllegalStateException(
                            "recovered Shop payment or reward no longer fits"));
                } catch (RuntimeException ex) {
                    throw new AtomicBenefitReapplyException(
                            "recovered Shop exchange failed before player state changed", true, ex);
                }
                AtomicBenefitPlayerHandoff.InventoryOutcome outcome =
                        AtomicBenefitPlayerHandoff.applyExactInventory(
                                player.getInventory()::getStorageContents,
                                contents -> {
                                    InventoryExchangePlanner.ApplicationResult result =
                                            plan.apply(contents);
                                    return result.applied()
                                            ? Optional.of(result.updatedContents())
                                            : Optional.empty();
                                },
                                () -> setAtomicBenefitMarker(
                                        player, receipt.playerSequence()),
                                player.getInventory()::setStorageContents
                        );
                if (outcome == AtomicBenefitPlayerHandoff.InventoryOutcome.DRIFTED) {
                    throw new AtomicBenefitReapplyException(
                            "inventory drifted during recovered Shop exchange", true, null);
                }
            }
            case BOOST_USE -> {
                AtomicMutationPayloadCodec.PotionEffectSpec spec;
                PotionEffectType effectType;
                PotionEffect requested;
                try {
                    spec = AtomicMutationPayloadCodec.decodePotionEffect(receipt.payload());
                    effectType = Registry.EFFECT.get(spec.typeKey());
                    if (effectType == null) {
                        throw new IllegalStateException(
                                "recovered Boost effect type is unavailable");
                    }
                    requested = new PotionEffect(
                            effectType,
                            spec.durationTicks(),
                            spec.amplifier(),
                            spec.ambient(),
                            spec.particles(),
                            spec.icon()
                    );
                } catch (RuntimeException ex) {
                    throw new AtomicBenefitReapplyException(
                            "recovered Boost failed before player state changed", true, ex);
                }
                AtomicBenefitPlayerHandoff.BoostOutcome outcome =
                        AtomicBenefitPlayerHandoff.applyBoost(
                                AtomicBenefitPlayerHandoff.BoostMode.RECOVERY,
                                requested,
                                () -> player.getPotionEffect(effectType),
                                (current, effect) -> BoostEffectPolicy.decide(current, effect)
                                        == BoostEffectPolicy.Decision.APPLY,
                                BoostEffectPolicy::applied,
                                BoostEffectPolicy::sameEffectWithTickTolerance,
                                () -> setAtomicBenefitMarker(
                                        player, receipt.playerSequence()),
                                effect -> player.addPotionEffect(effect, true)
                        );
                if (outcome == AtomicBenefitPlayerHandoff.BoostOutcome.BLOCKED_CURRENT) {
                    throw new AtomicBenefitReapplyException(
                            "recovered Boost is blocked by an incomparable live effect",
                            false,
                            null
                    );
                }
                if (outcome == AtomicBenefitPlayerHandoff.BoostOutcome.REJECTED
                        || outcome == AtomicBenefitPlayerHandoff.BoostOutcome.AMBIGUOUS) {
                    throw new IllegalStateException(
                            "recovered Boost effect application was not durably confirmed");
                }
            }
        }
    }

    private <T> void completeAtomicBenefitRecoveryStep(
            CompletableFuture<T> future,
            Player player,
            UUID hydrationToken,
            String failureMessage,
            Consumer<T> success
    ) {
        future.whenComplete((result, throwable) -> runMain(() -> {
            if (!ownsHydration(player, hydrationToken)) {
                return;
            }
            if (throwable != null) {
                quarantineAtomicBenefit(player, failureMessage, throwable);
                return;
            }
            success.accept(result);
        }));
    }

    private <T> void completeAssignmentTurnInRecoveryStep(
            CompletableFuture<T> future,
            Player player,
            UUID hydrationToken,
            String failureMessage,
            Consumer<T> success
    ) {
        future.whenComplete((result, throwable) -> runMain(() -> {
            if (!ownsHydration(player, hydrationToken)) {
                return;
            }
            if (throwable != null) {
                quarantineAssignmentTurnIn(player, failureMessage, throwable);
                return;
            }
            success.accept(result);
        }));
    }

    private <T> T retryStorageBoundary(Supplier<T> action) {
        try {
            return action.get();
        } catch (RuntimeException firstFailure) {
            try {
                return action.get();
            } catch (RuntimeException retryFailure) {
                firstFailure.addSuppressed(retryFailure);
                throw firstFailure;
            }
        }
    }

    private PaidMembershipReceiptMatch matchedPaidMembershipReceipt(
            Player player,
            PaidMembershipMarker marker,
            PaidMembershipRecoveryLookup lookup
    ) {
        PaidMembershipReceipt markerReceipt = lookup.markerReceipt();
        PaidMembershipReceipt unsettled = lookup.unsettledReceipt();
        if (marker.present()) {
            if (markerReceipt == null
                    || !markerReceipt.mutation().playerUuid().equals(player.getUniqueId())
                    || unsettled != null && !unsettled.operationId().equals(markerReceipt.operationId())) {
                return PaidMembershipReceiptMatch.invalid();
            }
            return PaidMembershipReceiptMatch.valid(markerReceipt);
        }
        if (unsettled != null && !unsettled.mutation().playerUuid().equals(player.getUniqueId())) {
            return PaidMembershipReceiptMatch.invalid();
        }
        return PaidMembershipReceiptMatch.valid(unsettled);
    }

    private void resumeRecoveredPaidMembership(
            Player player,
            UUID operationId,
            boolean settle,
            UUID hydrationToken,
            Runnable readyToHydrate
    ) {
        CompletableFuture<PaidMembershipReceipt> future = supplyStorage(
                repo -> advanceRecoveredPaidMembership(repo, operationId, settle));
        completeRecoveredPaidMembershipAttempt(
                future, player, operationId, settle, hydrationToken, readyToHydrate, true);
    }

    private PaidMembershipReceipt advanceRecoveredPaidMembership(
            GuildRepository repo,
            UUID operationId,
            boolean settle
    ) {
        PaidMembershipReceipt current = repo.paidMembershipReceipt(operationId);
        if (current == null) {
            throw new IllegalStateException("Paid membership receipt disappeared during recovery");
        }
        if (current.state() == PaidMembershipReceipt.State.DEBITED) {
            PaidMembershipReceiptFinalizationResult result =
                    repo.finalizePaidMembershipReceipt(operationId, now());
            if (!result.committed()) {
                throw new IllegalStateException(
                        "Recovered paid membership did not commit: " + result.outcome());
            }
            current = result.receipt();
        }
        if (settle && current.state() == PaidMembershipReceipt.State.COMMITTED) {
            current = repo.settlePaidMembershipReceipt(operationId, now());
        }
        if (current.state() != PaidMembershipReceipt.State.COMMITTED
                && current.state() != PaidMembershipReceipt.State.SETTLED) {
            throw new IllegalStateException(
                    "Recovered paid membership stopped in unexpected state " + current.state());
        }
        return current;
    }

    private void completeRecoveredPaidMembershipAttempt(
            CompletableFuture<PaidMembershipReceipt> future,
            Player player,
            UUID operationId,
            boolean settle,
            UUID hydrationToken,
            Runnable readyToHydrate,
            boolean retry
    ) {
        future.whenComplete((receipt, throwable) -> {
            if (throwable != null && retry) {
                completeRecoveredPaidMembershipAttempt(
                        supplyStorage(repo -> advanceRecoveredPaidMembership(repo, operationId, settle)),
                        player,
                        operationId,
                        settle,
                        hydrationToken,
                        readyToHydrate,
                        false
                );
                return;
            }
            runMain(() -> {
                if (!ownsHydration(player, hydrationToken)) {
                    return;
                }
                if (throwable != null) {
                    quarantinePaidMembership(player, "could not advance paid-membership recovery", throwable);
                    return;
                }
                if (receipt.state() == PaidMembershipReceipt.State.SETTLED) {
                    provisionalPaidMembershipOperations.remove(player.getUniqueId());
                    clearPaidMembershipMarkerAndSave(player);
                } else {
                    provisionalPaidMembershipOperations.put(player.getUniqueId(), operationId);
                }
                readyToHydrate.run();
            });
        });
    }

    private void settleRecoveredPaidMembership(
            Player player,
            UUID operationId,
            UUID hydrationToken,
            Runnable readyToHydrate
    ) {
        CompletableFuture<PaidMembershipReceipt> future = supplyStorage(
                repo -> repo.settlePaidMembershipReceipt(operationId, now()));
        completeRecoveredPaidMembershipAttempt(
                future, player, operationId, true, hydrationToken, readyToHydrate, true);
    }

    private void reapplyRecoveredPaidMembershipDebit(
            Player player,
            PaidMembershipReceipt receipt,
            UUID hydrationToken,
            Runnable readyToHydrate
    ) {
        ItemStack[] liveContents = player.getInventory().getStorageContents();
        InventoryPaymentPlanner.PaymentPlan payment = InventoryPaymentPlanner.planExact(
                liveContents, receipt.debit()).orElse(null);
        if (payment == null) {
            quarantinePaidMembership(
                    player,
                    "recorded guild payment is unavailable in the freshly loaded inventory",
                    null
            );
            return;
        }
        InventoryPaymentPlanner.ApplicationResult application = payment.apply(liveContents);
        if (!application.applied()) {
            quarantinePaidMembership(player, "inventory changed during paid-membership recovery", null);
            return;
        }

        PaidMembershipReceipt recoveringReceipt;
        try {
            // This short synchronous SQLite transition is the durable side of
            // the cross-resource boundary; Bukkit inventory remains untouched
            // until RECOVERING is committed.
            recoveringReceipt = repository.markPaidMembershipReceiptRecovering(
                    receipt.operationId(), now());
        } catch (RuntimeException firstFailure) {
            try {
                recoveringReceipt = repository.markPaidMembershipReceiptRecovering(
                        receipt.operationId(), now());
            } catch (RuntimeException retryFailure) {
                firstFailure.addSuppressed(retryFailure);
                quarantinePaidMembership(
                        player,
                        "could not start the durable paid-membership recovery boundary",
                        firstFailure
                );
                return;
            }
        }
        if (recoveringReceipt.state() != PaidMembershipReceipt.State.RECOVERING) {
            quarantinePaidMembership(
                    player,
                    "paid-membership receipt did not enter its recovery boundary",
                    null
            );
            return;
        }

        ItemStack[] originalContents = cloneStorageContents(liveContents);
        try {
            setPaidMembershipMarker(player, receipt.operationId());
            player.getInventory().setStorageContents(application.updatedContents());
        } catch (RuntimeException ex) {
            boolean restored = false;
            try {
                player.getInventory().setStorageContents(originalContents);
                clearPaidMembershipMarker(player);
                restored = true;
            } catch (RuntimeException rollbackFailure) {
                ex.addSuppressed(rollbackFailure);
            }
            if (restored) {
                abortPaidMembershipRecoveryBoundary(receipt.operationId(), ex);
            } else {
                markPaidMembershipQuarantinedInPlayerData(player, receipt.operationId(), ex);
            }
            quarantinePaidMembership(player, "could not reapply the recorded guild payment", ex);
            return;
        }

        PaidMembershipReceipt recoveredReceipt;
        try {
            recoveredReceipt = repository.completePaidMembershipRecoveryDebit(
                    receipt.operationId(), now());
        } catch (RuntimeException firstFailure) {
            try {
                recoveredReceipt = repository.completePaidMembershipRecoveryDebit(
                        receipt.operationId(), now());
            } catch (RuntimeException retryFailure) {
                firstFailure.addSuppressed(retryFailure);
                quarantinePaidMembership(
                        player,
                        "could not durably confirm the recovered paid guild debit",
                        firstFailure
                );
                return;
            }
        }
        savePlayerDataBestEffort(player, "persist recovered paid guild debit");
        Runnable recoveredReady = () -> {
            if (sameConnectedPlayer(player)) {
                player.sendMessage(Component.text(
                        "Your interrupted guild payment was recovered from its saved receipt.",
                        NamedTextColor.GREEN
                ));
            }
            readyToHydrate.run();
        };
        if (recoveredReceipt.state() == PaidMembershipReceipt.State.DEBITED) {
            resumeRecoveredPaidMembership(
                    player, receipt.operationId(), false, hydrationToken, recoveredReady);
            return;
        }
        if (recoveredReceipt.state() != PaidMembershipReceipt.State.COMMITTED) {
            quarantinePaidMembership(
                    player,
                    "paid-membership receipt left recovery in an unexpected state",
                    null
            );
            return;
        }
        provisionalPaidMembershipOperations.put(player.getUniqueId(), receipt.operationId());
        recoveredReady.run();
    }

    private void reapplyRecoveredAssignmentTurnInDebit(
            Player player,
            AssignmentTurnInReceipt receipt,
            UUID hydrationToken,
            Runnable recovered
    ) {
        ItemStack[] liveContents = player.getInventory().getStorageContents();
        AssignmentDeliveryPlanner.ExactDebitPlan delivery = AssignmentDeliveryPlanner.planExact(
                liveContents,
                receipt.debit(),
                this::potionType,
                this::isAssignmentDeliveryEligible
        ).orElse(null);
        if (delivery == null) {
            quarantineAssignmentTurnIn(
                    player,
                    "recorded assignment delivery is unavailable in the freshly loaded inventory",
                    null
            );
            return;
        }
        AssignmentDeliveryPlanner.ApplicationResult application = delivery.apply(liveContents);
        if (!application.applied()) {
            quarantineAssignmentTurnIn(player, "inventory changed during assignment recovery", null);
            return;
        }

        AssignmentTurnInReceipt recoveringReceipt;
        try {
            recoveringReceipt = retryStorageBoundary(() -> repository.markAssignmentTurnInReceiptRecovering(
                    receipt.operationId(), now()));
        } catch (RuntimeException ex) {
            quarantineAssignmentTurnIn(
                    player, "could not start the durable assignment recovery boundary", ex);
            return;
        }
        if (recoveringReceipt.state() != AssignmentTurnInReceipt.State.RECOVERING) {
            quarantineAssignmentTurnIn(player, "assignment receipt did not enter recovery", null);
            return;
        }

        ItemStack[] originalContents = cloneStorageContents(liveContents);
        try {
            appendAssignmentTurnInMarker(player, receipt.operationId());
            player.getInventory().setStorageContents(application.updatedContents());
        } catch (RuntimeException ex) {
            boolean restored = false;
            try {
                player.getInventory().setStorageContents(originalContents);
                AssignmentTurnInMarker marker = assignmentTurnInMarker(player);
                if (!marker.malformed()) {
                    Set<UUID> rollbackMarker = new LinkedHashSet<>(marker.operationIds());
                    rollbackMarker.remove(receipt.operationId());
                    restoreAssignmentTurnInMarker(player, rollbackMarker);
                }
                restored = true;
            } catch (RuntimeException rollbackFailure) {
                ex.addSuppressed(rollbackFailure);
            }
            if (restored) {
                try {
                    retryStorageBoundary(() -> repository.abortAssignmentTurnInRecoveryDebit(receipt.operationId()));
                } catch (RuntimeException abortFailure) {
                    ex.addSuppressed(abortFailure);
                }
            } else {
                markAssignmentTurnInQuarantinedInPlayerData(player, receipt.operationId(), ex);
            }
            quarantineAssignmentTurnIn(player, "could not reapply the recorded assignment delivery", ex);
            return;
        }

        AssignmentTurnInReceipt recoveredReceipt;
        try {
            recoveredReceipt = retryStorageBoundary(() -> repository.completeAssignmentTurnInRecoveryDebit(
                    receipt.operationId(), now()));
        } catch (RuntimeException ex) {
            quarantineAssignmentTurnIn(
                    player, "could not durably confirm the recovered assignment debit", ex);
            return;
        }
        savePlayerDataBestEffort(player, "persist recovered assignment delivery");
        if (recoveredReceipt.state() == AssignmentTurnInReceipt.State.COMMITTED) {
            recovered.run();
            return;
        }
        if (recoveredReceipt.state() != AssignmentTurnInReceipt.State.DEBITED) {
            quarantineAssignmentTurnIn(
                    player, "assignment receipt left recovery in an unexpected state", null);
            return;
        }
        CompletableFuture<AssignmentTurnInReceiptFinalizationResult> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.finalizeAssignmentTurnInReceipt(receipt.operationId(), now())));
        future.whenComplete((result, throwable) -> runMain(() -> {
            if (!ownsHydration(player, hydrationToken)) {
                return;
            }
            if (throwable != null || result == null || !result.committed()) {
                quarantineAssignmentTurnIn(
                        player,
                        "could not finalize the recovered assignment turn-in",
                        throwable
                );
                return;
            }
            recovered.run();
        }));
    }

    private boolean isAssignmentDeliveryEligible(ItemStack item) {
        if (item == null) {
            return false;
        }
        return !isAirMaterial(item.getType())
                && !isProtectedKitItem(item)
                && !isKitPackage(item)
                && !isKitPackagePreviewItem(item);
    }

    private void abortPaidMembershipRecoveryBoundary(UUID operationId, RuntimeException failure) {
        try {
            repository.abortPaidMembershipRecoveryDebit(operationId);
        } catch (RuntimeException firstFailure) {
            try {
                repository.abortPaidMembershipRecoveryDebit(operationId);
            } catch (RuntimeException retryFailure) {
                firstFailure.addSuppressed(retryFailure);
                failure.addSuppressed(firstFailure);
            }
        }
    }

    private void continueHydrationIfOwned(
            Player player,
            UUID hydrationToken,
            Runnable readyToHydrate
    ) {
        if (!ownsHydration(player, hydrationToken)) {
            return;
        }
        readyToHydrate.run();
    }

    private boolean ownsHydration(Player player, UUID hydrationToken) {
        return hydrationGate.owns(player.getUniqueId(), hydrationToken)
                && sameConnectedPlayer(player);
    }

    private void finishHydration(UUID playerUuid, UUID hydrationToken) {
        hydrationGate.finish(playerUuid, hydrationToken);
    }

    private void quarantinePaidMembership(Player player, String reason, Throwable throwable) {
        UUID playerUuid = player.getUniqueId();
        boolean connected = sameConnectedPlayer(player);
        if (connected) {
            clearGuildIdentityDisplay(player);
        }
        List<PlayerDataWaiter> waiters = hasConnectedReplacementPlayer(player)
                ? null
                : clearForgottenPlayerState(playerUuid);
        paidMembershipQuarantined.add(playerUuid);
        notifyHydrationFailure(
                waiters,
                "recovery_required",
                "Paid membership recovery requires operator review."
        );
        if (connected) {
            player.sendMessage(Component.text(
                    "Guild payment recovery is paused to protect your items. Please contact an administrator.",
                    NamedTextColor.RED
            ));
        }
        if (throwable != null) {
            logFailure(reason, throwable);
        } else if (plugin != null) {
            plugin.getLogger().severe("Paid membership recovery quarantined " + playerUuid + ": " + reason);
        }
    }

    private void quarantineAssignmentTurnIn(Player player, String reason, Throwable throwable) {
        UUID playerUuid = player.getUniqueId();
        boolean connected = sameConnectedPlayer(player);
        if (connected) {
            clearGuildIdentityDisplay(player);
        }
        List<PlayerDataWaiter> waiters = hasConnectedReplacementPlayer(player)
                ? null
                : clearForgottenPlayerState(playerUuid);
        assignmentTurnInQuarantined.add(playerUuid);
        releaseAssignmentTurnInGate(player, false);
        notifyHydrationFailure(
                waiters,
                "recovery_required",
                "Assignment recovery requires operator review."
        );
        if (connected) {
            player.sendMessage(Component.text(
                    "Assignment delivery recovery is paused to protect your items. Please contact an administrator.",
                    NamedTextColor.RED
            ));
        }
        if (throwable != null) {
            logFailure(reason, throwable);
        } else if (plugin != null) {
            plugin.getLogger().severe("Assignment turn-in recovery quarantined " + playerUuid + ": " + reason);
        }
    }

    private void quarantineAtomicBenefit(Player player, String reason, Throwable throwable) {
        UUID playerUuid = player.getUniqueId();
        boolean connected = sameConnectedPlayer(player);
        if (connected) {
            clearGuildIdentityDisplay(player);
        }
        List<PlayerDataWaiter> waiters = hasConnectedReplacementPlayer(player)
                ? null
                : clearForgottenPlayerState(playerUuid);
        atomicBenefitQuarantined.add(playerUuid);
        assignmentProgressBuffer.end(playerUuid);
        membershipMutationGate.end(playerUuid);
        notifyHydrationFailure(
                waiters,
                "recovery_required",
                "Atomic benefit recovery requires operator review."
        );
        if (connected) {
            player.sendMessage(Component.text(
                    "A Kit, Boost, or Shop recovery is paused to protect your items. Please contact an administrator.",
                    NamedTextColor.RED
            ));
        }
        if (throwable != null) {
            logFailure(reason, throwable);
        } else if (plugin != null) {
            plugin.getLogger().severe("Atomic benefit recovery quarantined " + playerUuid + ": " + reason);
        }
    }

    private void quarantineKitPackageUnpack(Player player, String reason, Throwable throwable) {
        UUID playerUuid = player.getUniqueId();
        boolean connected = sameConnectedPlayer(player);
        if (connected) {
            clearGuildIdentityDisplay(player);
        }
        List<PlayerDataWaiter> waiters = hasConnectedReplacementPlayer(player)
                ? null
                : clearForgottenPlayerState(playerUuid);
        kitPackageUnpackQuarantined.add(playerUuid);
        assignmentProgressBuffer.end(playerUuid);
        membershipMutationGate.end(playerUuid);
        notifyHydrationFailure(
                waiters,
                "recovery_required",
                "Kit-package recovery requires operator review."
        );
        if (connected) {
            player.sendMessage(Component.text(
                    "Kit-package recovery is paused to protect your items. Reconnect after an administrator checks the recovery record.",
                    NamedTextColor.RED
            ));
        }
        if (throwable != null) {
            logFailure(reason, throwable);
        } else if (plugin != null) {
            plugin.getLogger().severe("Kit-package unpack recovery quarantined "
                    + playerUuid + ": " + reason);
        }
    }

    private boolean sameConnectedPlayer(Player player) {
        if (plugin == null) {
            return false;
        }
        return PlayerSessionBinding.isCurrent(
                player,
                Bukkit.getPlayer(player.getUniqueId()),
                Player::isConnected
        );
    }

    private boolean hasConnectedReplacementPlayer(Player player) {
        Player current = Bukkit.getPlayer(player.getUniqueId());
        return PlayerSessionBinding.hasConnectedReplacement(
                player,
                current,
                Player::isConnected
        );
    }

    private PaidMembershipMarker paidMembershipMarker(Player player) {
        if (paidMembershipOperationKey == null) {
            return PaidMembershipMarker.absent();
        }
        PersistentDataContainer data = player.getPersistentDataContainer();
        if (!data.has(paidMembershipOperationKey)) {
            return PaidMembershipMarker.absent();
        }
        if (!data.has(paidMembershipOperationKey, PersistentDataType.STRING)) {
            return PaidMembershipMarker.malformedValue();
        }
        try {
            String value = data.get(paidMembershipOperationKey, PersistentDataType.STRING);
            if (value == null) {
                return PaidMembershipMarker.malformedValue();
            }
            return PaidMembershipMarker.present(UUID.fromString(value));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return PaidMembershipMarker.malformedValue();
        }
    }

    private AssignmentTurnInMarker assignmentTurnInMarker(Player player) {
        if (assignmentTurnInOperationsKey == null) {
            return AssignmentTurnInMarker.absent();
        }
        PersistentDataContainer data = player.getPersistentDataContainer();
        if (!data.has(assignmentTurnInOperationsKey)) {
            return AssignmentTurnInMarker.absent();
        }
        if (!data.has(assignmentTurnInOperationsKey, PersistentDataType.STRING)) {
            return AssignmentTurnInMarker.malformedValue();
        }
        try {
            String value = data.get(assignmentTurnInOperationsKey, PersistentDataType.STRING);
            AssignmentTurnInMarkerJournal.ParseResult parsed = AssignmentTurnInMarkerJournal.parse(value);
            if (!parsed.valid() || parsed.operationIds().isEmpty()) {
                return parsed.valid()
                        ? AssignmentTurnInMarker.absent()
                        : AssignmentTurnInMarker.malformedValue();
            }
            return AssignmentTurnInMarker.present(parsed.operationIds());
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return AssignmentTurnInMarker.malformedValue();
        }
    }

    private AtomicBenefitMarker atomicBenefitMarker(Player player) {
        if (atomicBenefitSequenceKey == null) {
            return AtomicBenefitMarker.absent();
        }
        PersistentDataContainer data = player.getPersistentDataContainer();
        if (!data.has(atomicBenefitSequenceKey)) {
            return AtomicBenefitMarker.absent();
        }
        if (!data.has(atomicBenefitSequenceKey, PersistentDataType.LONG)) {
            return AtomicBenefitMarker.malformedValue();
        }
        try {
            Long value = data.get(atomicBenefitSequenceKey, PersistentDataType.LONG);
            if (value == null || value <= 0L) {
                return AtomicBenefitMarker.malformedValue();
            }
            return AtomicBenefitMarker.present(value);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return AtomicBenefitMarker.malformedValue();
        }
    }

    private KitPackageUnpackMarker kitPackageUnpackMarker(Player player) {
        if (kitPackageUnpackJournalKey == null) {
            return KitPackageUnpackMarker.absent();
        }
        PersistentDataContainer data = player.getPersistentDataContainer();
        if (!data.has(kitPackageUnpackJournalKey)) {
            return KitPackageUnpackMarker.absent();
        }
        if (!data.has(kitPackageUnpackJournalKey, PersistentDataType.BYTE_ARRAY)) {
            return KitPackageUnpackMarker.malformedValue();
        }
        try {
            byte[] payload = data.get(
                    kitPackageUnpackJournalKey, PersistentDataType.BYTE_ARRAY);
            if (payload == null) {
                return KitPackageUnpackMarker.malformedValue();
            }
            return KitPackageUnpackMarker.present(
                    KitPackageUnpackJournal.decodeMarker(payload));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return KitPackageUnpackMarker.malformedValue();
        }
    }

    private void setPaidMembershipMarker(Player player, UUID operationId) {
        if (paidMembershipOperationKey == null) {
            throw new IllegalStateException("Paid membership markers require a running plugin");
        }
        player.getPersistentDataContainer().set(
                paidMembershipOperationKey, PersistentDataType.STRING, operationId.toString());
    }

    private void setAssignmentTurnInMarker(Player player, Set<UUID> operationIds) {
        if (assignmentTurnInOperationsKey == null) {
            throw new IllegalStateException("Assignment turn-in markers require a running plugin");
        }
        if (operationIds == null || operationIds.isEmpty()) {
            player.getPersistentDataContainer().remove(assignmentTurnInOperationsKey);
            return;
        }
        player.getPersistentDataContainer().set(
                assignmentTurnInOperationsKey,
                PersistentDataType.STRING,
                AssignmentTurnInMarkerJournal.encode(operationIds)
        );
    }

    private void setAtomicBenefitMarker(Player player, long playerSequence) {
        if (atomicBenefitSequenceKey == null) {
            throw new IllegalStateException("Atomic benefit markers require a running plugin");
        }
        if (playerSequence <= 0L) {
            throw new IllegalArgumentException("Atomic benefit sequence must be positive");
        }
        AtomicBenefitMarker current = atomicBenefitMarker(player);
        if (current.malformed()) {
            throw new IllegalStateException("Atomic benefit marker is malformed");
        }
        if (current.present() && current.sequence() > playerSequence) {
            throw new IllegalStateException("Atomic benefit marker cannot move backwards");
        }
        player.getPersistentDataContainer().set(
                atomicBenefitSequenceKey,
                PersistentDataType.LONG,
                playerSequence
        );
    }

    private void setKitPackageUnpackMarker(Player player, UUID operationId) {
        if (kitPackageUnpackJournalKey == null) {
            throw new IllegalStateException("Kit-package markers require a running plugin");
        }
        player.getPersistentDataContainer().set(
                kitPackageUnpackJournalKey,
                PersistentDataType.BYTE_ARRAY,
                KitPackageUnpackJournal.encodeMarker(operationId)
        );
    }

    private void clearKitPackageUnpackMarker(Player player) {
        if (kitPackageUnpackJournalKey != null) {
            player.getPersistentDataContainer().remove(kitPackageUnpackJournalKey);
        }
    }

    private KitPackageUnpackSnapshots kitPackageUnpackSnapshots(
            KitPackageUnpackReceipt receipt
    ) {
        ItemStack[] original = KitPackageUnpackJournal.decodeSnapshot(
                receipt.originalSnapshot());
        ItemStack[] planned = KitPackageUnpackJournal.decodeSnapshot(
                receipt.plannedSnapshot());
        if (original.length != planned.length) {
            throw new IllegalArgumentException(
                    "Kit-package receipt snapshots have different inventory sizes");
        }
        return new KitPackageUnpackSnapshots(original, planned);
    }

    private Set<UUID> appendAssignmentTurnInMarker(Player player, UUID operationId) {
        AssignmentTurnInMarker marker = assignmentTurnInMarker(player);
        if (marker.malformed()) {
            throw new IllegalStateException("Assignment turn-in marker journal is malformed");
        }
        Set<UUID> previous = new LinkedHashSet<>(marker.operationIds());
        Set<UUID> next = new LinkedHashSet<>(previous);
        next.add(operationId);
        setAssignmentTurnInMarker(player, next);
        return Set.copyOf(previous);
    }

    private void restoreAssignmentTurnInMarker(Player player, Set<UUID> operationIds) {
        setAssignmentTurnInMarker(player, operationIds == null ? Set.of() : operationIds);
    }

    private void markPaidMembershipQuarantinedInPlayerData(
            Player player,
            UUID operationId,
            RuntimeException failure
    ) {
        if (paidMembershipOperationKey == null) {
            return;
        }
        try {
            player.getPersistentDataContainer().set(
                    paidMembershipOperationKey,
                    PersistentDataType.STRING,
                    "quarantined:" + operationId
            );
            player.saveData();
        } catch (RuntimeException markerFailure) {
            failure.addSuppressed(markerFailure);
        }
    }

    private void markAssignmentTurnInQuarantinedInPlayerData(
            Player player,
            UUID operationId,
            RuntimeException failure
    ) {
        if (assignmentTurnInOperationsKey == null) {
            return;
        }
        try {
            player.getPersistentDataContainer().set(
                    assignmentTurnInOperationsKey,
                    PersistentDataType.STRING,
                    "quarantined:" + operationId
            );
            player.saveData();
        } catch (RuntimeException markerFailure) {
            failure.addSuppressed(markerFailure);
        }
    }

    private void clearPaidMembershipMarker(Player player) {
        if (paidMembershipOperationKey != null) {
            player.getPersistentDataContainer().remove(paidMembershipOperationKey);
        }
    }

    private void clearAssignmentTurnInMarker(Player player) {
        if (assignmentTurnInOperationsKey != null) {
            player.getPersistentDataContainer().remove(assignmentTurnInOperationsKey);
        }
    }

    private void clearPaidMembershipMarkerAndSave(Player player) {
        clearPaidMembershipMarker(player);
        savePlayerDataBestEffort(player, "persist paid guild marker cleanup");
    }

    private void savePlayerDataBestEffort(Player player, String operation) {
        try {
            player.saveData();
        } catch (RuntimeException ex) {
            logFailure(operation + "; receipt recovery remains idempotent", ex);
        }
    }

    /**
     * Persists an Atomic Kit/Boost/Shop handoff without allowing SQLite to
     * advance past an uncertain player-data save. The durable ambiguity flag
     * is intentionally left set on every failure path.
     */
    void persistAtomicBenefitPlayerData(
            Player player,
            AtomicBenefitReceipt receipt,
            String operation,
            BooleanSupplier sessionCurrent,
            Consumer<AtomicBenefitReceipt> success,
            Consumer<Throwable> failure
    ) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(receipt, "receipt");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(sessionCurrent, "sessionCurrent");
        Objects.requireNonNull(success, "success");
        Objects.requireNonNull(failure, "failure");

        CompletableFuture<AtomicBenefitReceipt> ambiguousFuture = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.markAtomicBenefitPlayerDataAmbiguous(
                        receipt.operationId())));
        ambiguousFuture.whenComplete((ambiguous, ambiguityThrowable) -> runMain(() -> {
            if (ambiguityThrowable != null || ambiguous == null
                    || !ambiguous.playerDataAmbiguous()) {
                failure.accept(ambiguityThrowable != null
                        ? ambiguityThrowable
                        : new IllegalStateException(
                                operation + ": player-data ambiguity was not persisted"));
                return;
            }
            if (!sessionCurrent.getAsBoolean()) {
                failure.accept(new IllegalStateException(
                        operation + ": player session changed before save"));
                return;
            }
            try {
                player.saveData();
            } catch (RuntimeException ex) {
                failure.accept(ex);
                return;
            }

            CompletableFuture<AtomicBenefitReceipt> confirmedFuture = supplyStorage(repo ->
                    retryStorageBoundary(() -> repo.confirmAtomicBenefitPlayerDataPersisted(
                            receipt.operationId())));
            confirmedFuture.whenComplete((confirmed, confirmThrowable) -> runMain(() -> {
                if (confirmThrowable != null || confirmed == null
                        || confirmed.playerDataAmbiguous()) {
                    failure.accept(confirmThrowable != null
                            ? confirmThrowable
                            : new IllegalStateException(
                                    operation + ": player-data persistence was not confirmed"));
                    return;
                }
                verifiedAtomicBenefitWatermarks.put(
                        player.getUniqueId(), receipt.playerSequence());
                success.accept(confirmed);
            }));
        }));
    }

    private ItemStack[] cloneStorageContents(ItemStack[] contents) {
        ItemStack[] copy = new ItemStack[contents.length];
        for (int index = 0; index < contents.length; index++) {
            copy[index] = contents[index] == null ? null : contents[index].clone();
        }
        return copy;
    }

    public void forgetPlayer(UUID playerUuid) {
        forgetPlayerState(playerUuid, true);
    }

    private void forgetPlayerState(UUID playerUuid, boolean clearFreshJoinRequirement) {
        if (clearFreshJoinRequirement) {
            freshJoinHydrationRequirement.forgetPlayer(playerUuid);
        }
        List<PlayerDataWaiter> waiters = clearForgottenPlayerState(playerUuid);
        notifyHydrationFailure(
                waiters,
                "state_unavailable",
                "Player guild state became unavailable before the request completed."
        );
    }

    public boolean forgetPlayer(Player player) {
        if (!PlayerSessionBinding.quitOwnsCleanup(
                player,
                Bukkit.getPlayer(player.getUniqueId()),
                Player::isConnected
        )) {
            return false;
        }
        forgetPlayerState(player.getUniqueId(), true);
        return true;
    }

    private List<PlayerDataWaiter> clearForgottenPlayerState(UUID playerUuid) {
        List<PlayerDataWaiter> waiters = hydrationWaiters.remove(playerUuid);
        clearPlayerCaches(playerUuid);
        hydrationGate.forget(playerUuid);
        assignmentRefreshInProgress.remove(playerUuid);
        preferenceMutationInProgress.remove(playerUuid);
        provisionalPaidMembershipOperations.remove(playerUuid);
        provisionalAssignmentTurnInOperations.remove(playerUuid);
        provisionalKitPackageUnpackOperations.remove(playerUuid);
        verifiedAtomicBenefitWatermarks.remove(playerUuid);
        paidMembershipQuarantined.remove(playerUuid);
        assignmentTurnInQuarantined.remove(playerUuid);
        atomicBenefitQuarantined.remove(playerUuid);
        kitPackageUnpackQuarantined.remove(playerUuid);
        return waiters;
    }

    private void failHydrationWaiters(UUID playerUuid, String code, String message) {
        notifyHydrationFailure(hydrationWaiters.remove(playerUuid), code, message);
    }

    private void notifyHydrationSuccess(List<PlayerDataWaiter> waiters, PlayerData data) {
        if (waiters == null) {
            return;
        }
        TrustedResult<Void> replacedSession = TrustedResult.fail(
                "state_unavailable",
                "Player session changed before guild state finished loading."
        );
        for (PlayerDataWaiter waiter : waiters) {
            try {
                if (sameConnectedPlayer(waiter.player())) {
                    waiter.success().accept(data);
                } else {
                    waiter.failure().accept(replacedSession);
                }
            } catch (RuntimeException ex) {
                logFailure("complete player hydration request", ex);
            }
        }
    }

    private void notifyHydrationFailure(
            List<PlayerDataWaiter> waiters,
            String code,
            String message
    ) {
        if (waiters == null) {
            return;
        }
        TrustedResult<Void> failure = TrustedResult.fail(code, message);
        for (PlayerDataWaiter waiter : waiters) {
            try {
                waiter.failure().accept(failure);
            } catch (RuntimeException ex) {
                logFailure("fail player hydration request", ex);
            }
        }
    }

    private void clearPlayerCaches(UUID playerUuid) {
        stateCache.remove(playerUuid);
        assignmentCache.remove(playerUuid);
        kitCooldownCache.remove(playerUuid);
        assignmentStreakCache.remove(playerUuid);
        taskScoreboardPreferenceCache.remove(playerUuid);
        guildPrefixPreferenceCache.remove(playerUuid);
        passivePerksPreferenceCache.remove(playerUuid);
        passivePerkPreferenceCache.remove(playerUuid);
        guildIdentityPrefixCache.remove(playerUuid);
        guildIdentityTabBaseCache.remove(playerUuid);
        guildIdentityTabNameCache.remove(playerUuid);
        if (taskScoreboards != null) {
            taskScoreboards.forgetPlayer(playerUuid);
        }
    }

    public void refreshTaskScoreboards() {
        if (taskScoreboards == null || catalog == null) {
            return;
        }
        Bukkit.getOnlinePlayers().forEach(player -> refreshTaskScoreboard(player, true));
    }

    public Component cachedGuildIdentityPrefix(Player player) {
        return guildIdentityPrefixCache.get(player.getUniqueId());
    }

    private void updateGuildIdentityDisplay(Player player) {
        UUID playerUuid = player.getUniqueId();
        Component prefix = guildIdentityPrefix(playerUuid);
        Component currentTabName = currentTabName(player);
        Component lastAppliedTabName = guildIdentityTabNameCache.get(playerUuid);
        Component baseTabName = currentTabName;
        if (lastAppliedTabName != null && currentTabName.equals(lastAppliedTabName)) {
            baseTabName = guildIdentityTabBaseCache.getOrDefault(playerUuid, Component.text(player.getName()));
        }
        if (prefix == null) {
            guildIdentityPrefixCache.remove(playerUuid);
            guildIdentityTabNameCache.remove(playerUuid);
            Component previousBase = guildIdentityTabBaseCache.remove(playerUuid);
            if (previousBase != null && lastAppliedTabName != null && currentTabName.equals(lastAppliedTabName)) {
                player.playerListName(previousBase);
            }
            return;
        }
        guildIdentityPrefixCache.put(playerUuid, prefix);
        guildIdentityTabBaseCache.put(playerUuid, baseTabName);
        Component tabName = Component.empty().append(prefix).append(baseTabName);
        guildIdentityTabNameCache.put(playerUuid, tabName);
        player.playerListName(tabName);
    }

    private void clearGuildIdentityDisplay(Player player) {
        UUID playerUuid = player.getUniqueId();
        Component currentTabName = currentTabName(player);
        Component lastAppliedTabName = guildIdentityTabNameCache.remove(playerUuid);
        Component previousBase = guildIdentityTabBaseCache.remove(playerUuid);
        guildIdentityPrefixCache.remove(playerUuid);
        if (previousBase != null && lastAppliedTabName != null && currentTabName.equals(lastAppliedTabName)) {
            player.playerListName(previousBase);
        }
    }

    private Component currentTabName(Player player) {
        Component current = player.playerListName();
        return current == null ? Component.text(player.getName()) : current;
    }

    private Component guildIdentityPrefix(UUID playerUuid) {
        if (!guildPrefixPreference(playerUuid) || catalog == null) {
            return null;
        }
        PlayerGuildState state = stateCache.get(playerUuid);
        if (state == null || !state.hasGuild()) {
            return null;
        }
        GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
        if (guild == null) {
            return null;
        }
        return Component.text(guildRank(guild, state.level()) + " ", NamedTextColor.GOLD);
    }

    public boolean isProtectedKitItem(ItemStack item) {
        if (item == null || isAirMaterial(item.getType()) || kitItemKey == null) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(kitItemKey, PersistentDataType.BYTE);
    }

    public boolean isUnauthorizedKitItem(Player player, ItemStack item) {
        if (!isProtectedKitItem(item)) {
            return false;
        }
        String owner = protectedKitItemOwner(item);
        return owner == null || !owner.equals(player.getUniqueId().toString());
    }

    public boolean isProtectedKitItemRenameAttempt(AnvilView view) {
        ItemStack first = view.getTopInventory().getFirstItem();
        if (!isProtectedKitItem(first)) {
            return false;
        }
        String renameText = view.getRenameText();
        if (renameText == null) {
            return false;
        }
        String originalName = protectedKitItemName(first);
        return originalName == null || !renameText.equals(originalName);
    }

    private String protectedKitItemOwner(ItemStack item) {
        if (!isProtectedKitItem(item) || kitItemOwnerKey == null) {
            return null;
        }
        ItemMeta meta = item.getItemMeta();
        return meta == null ? null : meta.getPersistentDataContainer().get(kitItemOwnerKey, PersistentDataType.STRING);
    }

    private String protectedKitItemName(ItemStack item) {
        if (!isProtectedKitItem(item) || kitItemNameKey == null) {
            return null;
        }
        ItemMeta meta = item.getItemMeta();
        return meta == null ? null : meta.getPersistentDataContainer().get(kitItemNameKey, PersistentDataType.STRING);
    }

    public boolean isKitPackage(ItemStack item) {
        if (item == null || isAirMaterial(item.getType()) || kitPackageKey == null) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(kitPackageKey, PersistentDataType.BYTE);
    }

    public boolean isKitPackagePreviewItem(ItemStack item) {
        if (item == null || isAirMaterial(item.getType()) || kitPackagePreviewItemKey == null) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(kitPackagePreviewItemKey, PersistentDataType.BYTE);
    }

    public boolean removeKitPackagePreviewItems(Player player) {
        boolean removed = false;
        PlayerInventory inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            if (isKitPackagePreviewItem(inventory.getItem(slot))) {
                inventory.setItem(slot, null);
                removed = true;
            }
        }
        if (isKitPackagePreviewItem(inventory.getItemInOffHand())) {
            inventory.setItemInOffHand(null);
            removed = true;
        }
        if (isKitPackagePreviewItem(player.getItemOnCursor())) {
            player.setItemOnCursor(null);
            removed = true;
        }
        return removed;
    }

    public void scheduleKitPackagePreviewCleanup(Player player) {
        if (plugin == null) {
            removeKitPackagePreviewItems(player);
            return;
        }
        mainThread.nextTurn(() -> {
            removeKitPackagePreviewItems(player);
            mainThread.nextTurn(() -> removeKitPackagePreviewItems(player));
        });
    }

    public boolean openKitPackage(Player player, EquipmentSlot hand, ItemStack item) {
        if (!isKitPackage(item) || isUnauthorizedKitItem(player, item)) {
            return false;
        }
        if (hand == EquipmentSlot.OFF_HAND) {
            player.sendMessage(Component.text(
                    "Move that Kit package into your main inventory before opening it.",
                    NamedTextColor.YELLOW
            ));
            return true;
        }
        unpackKitPackage(player, player.getInventory().getHeldItemSlot(), item.clone());
        return true;
    }

    public boolean openKitPackageFromInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !isKitPackageOpenClick(event)) {
            return false;
        }
        ItemStack packageItem = event.getCurrentItem();
        if (!isKitPackage(packageItem)) {
            return false;
        }
        if (isUnauthorizedKitItem(player, packageItem)) {
            return false;
        }
        ItemStack packageSnapshot = packageItem.clone();
        event.setCancelled(true);
        if (event.getClickedInventory() != player.getInventory()
                || event.getSlot() < 0
                || event.getSlot() >= player.getInventory().getStorageContents().length) {
            player.sendMessage(Component.text(
                    "Move that Kit package into your main inventory before opening it.",
                    NamedTextColor.YELLOW
            ));
            return true;
        }
        int packageSlot = event.getSlot();
        Runnable openTask = () -> unpackKitPackage(player, packageSlot, packageSnapshot);
        if (plugin == null) {
            openTask.run();
        } else {
            mainThread.nextTurn(openTask);
        }
        return true;
    }

    /** Reserves and applies one exact package-to-rewards inventory transition. */
    private void unpackKitPackage(Player player, int packageSlot, ItemStack packageSnapshot) {
        UUID playerUuid = player.getUniqueId();
        if (!sameConnectedPlayer(player)) {
            return;
        }
        if (hydrationGate.isActive(playerUuid)) {
            player.sendMessage(Component.text(
                    "Guild state recovery is still running. Please wait before opening that Kit package.",
                    NamedTextColor.YELLOW
            ));
            return;
        }
        if (kitPackageUnpackQuarantined.contains(playerUuid)) {
            player.sendMessage(Component.text(
                    "Kit-package recovery is paused to protect your items. Please contact an administrator.",
                    NamedTextColor.RED
            ));
            return;
        }
        if (provisionalKitPackageUnpackOperations.containsKey(playerUuid)) {
            player.sendMessage(Component.text(
                    "Reconnect before opening another Kit package so the previous receipt can settle.",
                    NamedTextColor.YELLOW
            ));
            return;
        }
        if (!beginAtomicBenefitGate(player)) {
            player.sendMessage(Component.text(
                    "Another guild action is already in progress. Please wait a moment.",
                    NamedTextColor.YELLOW
            ));
            return;
        }

        InventoryPackageUnpackPlanner.UnpackPlan plan;
        ItemStack[] original;
        ItemStack[] planned;
        byte[] originalSnapshot;
        byte[] plannedSnapshot;
        UUID operationId = UUID.randomUUID();
        Instant preparedAt = now();
        try {
            if (kitPackageUnpackJournalKey == null) {
                throw new IllegalStateException("Kit-package unpack receipts require a running plugin");
            }
            KitPackageUnpackMarker marker = kitPackageUnpackMarker(player);
            if (marker.present() || marker.malformed()) {
                throw new IllegalStateException(
                        "another Kit-package marker requires fresh-join reconciliation");
            }

            List<ItemStack> contents = kitPackageContents(packageSnapshot);
            if (contents.isEmpty()) {
                player.sendMessage(Component.text(
                        "That Kit package is empty.", NamedTextColor.YELLOW));
                releaseAtomicBenefitGate(player, true);
                return;
            }
            original = cloneStorageContents(player.getInventory().getStorageContents());
            plan = InventoryPackageUnpackPlanner.plan(
                    original,
                    packageSlot,
                    packageSnapshot,
                    contents
            ).orElse(null);
            if (plan == null) {
                messages.send(player, "inventory-full");
                releaseAtomicBenefitGate(player, true);
                return;
            }
            InventoryPackageUnpackPlanner.ApplicationResult application = plan.apply(
                    player.getInventory().getStorageContents());
            if (!application.applied()) {
                player.sendMessage(Component.text(
                        "Your inventory changed before the package opened. Please try again.",
                        NamedTextColor.YELLOW
                ));
                releaseAtomicBenefitGate(player, true);
                return;
            }
            planned = cloneStorageContents(application.updatedContents());
            originalSnapshot = KitPackageUnpackJournal.encodeSnapshot(original);
            plannedSnapshot = KitPackageUnpackJournal.encodeSnapshot(planned);
        } catch (RuntimeException ex) {
            releaseAtomicBenefitGate(player, true);
            if (sameConnectedPlayer(player)) {
                player.sendMessage(Component.text(
                        "Could not safely open that Kit package. Please try again.",
                        NamedTextColor.RED
                ));
            }
            logFailure("plan atomic Kit-package unpack", ex);
            return;
        }

        CompletableFuture<KitPackageUnpackReceiptPrepareResult> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.prepareKitPackageUnpackReceipt(
                        operationId,
                        playerUuid,
                        originalSnapshot,
                        plannedSnapshot,
                        preparedAt
                )));
        future.whenComplete((result, throwable) -> runMain(() -> {
            if (throwable != null || result == null) {
                reconcileKitPackageUnpackPrepare(
                        player,
                        operationId,
                        original,
                        planned,
                        originalSnapshot,
                        plannedSnapshot,
                        throwable
                );
                return;
            }
            handleKitPackageUnpackPrepared(
                    player, original, planned, result, null);
        }));
    }

    private void reconcileKitPackageUnpackPrepare(
            Player player,
            UUID operationId,
            ItemStack[] original,
            ItemStack[] planned,
            byte[] originalSnapshot,
            byte[] plannedSnapshot,
            Throwable prepareFailure
    ) {
        CompletableFuture<KitPackageUnpackReceipt> lookupFuture = supplyStorage(repo ->
                repo.kitPackageUnpackReceipt(operationId));
        lookupFuture.whenComplete((receipt, lookupFailure) -> runMain(() -> {
            if (lookupFailure != null) {
                if (prepareFailure != null) {
                    lookupFailure.addSuppressed(prepareFailure);
                }
                quarantineKitPackageUnpack(
                        player,
                        "could not reconcile Kit-package receipt preparation",
                        lookupFailure
                );
                return;
            }
            if (receipt == null) {
                releaseAtomicBenefitGate(player, true);
                if (sameConnectedPlayer(player)) {
                    player.sendMessage(Component.text(
                            "Could not reserve that Kit package. Please try again.",
                            NamedTextColor.RED
                    ));
                }
                if (prepareFailure != null) {
                    logFailure("prepare Kit-package unpack receipt", prepareFailure);
                }
                return;
            }
            if (!receipt.playerId().equals(player.getUniqueId())
                    || !java.util.Arrays.equals(
                    receipt.originalSnapshot(), originalSnapshot)
                    || !java.util.Arrays.equals(
                    receipt.plannedSnapshot(), plannedSnapshot)) {
                quarantineKitPackageUnpack(
                        player,
                        "prepared Kit-package receipt acknowledgement conflicts with its request",
                        prepareFailure
                );
                return;
            }
            handleKitPackageUnpackPrepared(
                    player,
                    original,
                    planned,
                    new KitPackageUnpackReceiptPrepareResult(
                            KitPackageUnpackReceiptPrepareResult.Outcome.REPLAYED,
                            receipt
                    ),
                    prepareFailure
            );
        }));
    }

    private void handleKitPackageUnpackPrepared(
            Player player,
            ItemStack[] original,
            ItemStack[] planned,
            KitPackageUnpackReceiptPrepareResult result,
            Throwable reconciledFailure
    ) {
        KitPackageUnpackReceipt receipt = result.receipt();
        boolean prepared = receipt != null
                && (result.outcome() == KitPackageUnpackReceiptPrepareResult.Outcome.PREPARED
                || result.outcome() == KitPackageUnpackReceiptPrepareResult.Outcome.REPLAYED)
                && receipt.state() == KitPackageUnpackReceipt.State.PREPARED;
        if (!prepared) {
            releaseAtomicBenefitGate(player, true);
            if (sameConnectedPlayer(player)) {
                String message = result.outcome()
                        == KitPackageUnpackReceiptPrepareResult.Outcome.PLAYER_HAS_ACTIVE
                        ? "Reconnect after the previous guild receipt settles, then try again."
                        : "Could not reserve that Kit package. Please try again.";
                player.sendMessage(Component.text(message, NamedTextColor.YELLOW));
            }
            return;
        }
        if (reconciledFailure != null) {
            logFailure("reconciled lost Kit-package prepare acknowledgement", reconciledFailure);
        }
        if (!sameConnectedPlayer(player)) {
            cancelPreparedKitPackageUnpack(
                    player,
                    receipt,
                    false,
                    "Player disconnected before the Kit package opened."
            );
            return;
        }
        if (MutationBoundaryHolds.held(
                plugin, MutationBoundary.KIT_PACKAGE_UNPACK_PREPARED, player, receipt.operationId(), null)) {
            return;
        }
        applyPreparedKitPackageUnpack(player, receipt, original, planned);
    }

    private void applyPreparedKitPackageUnpack(
            Player player,
            KitPackageUnpackReceipt receipt,
            ItemStack[] original,
            ItemStack[] planned
    ) {
        if (!sameConnectedPlayer(player)) {
            cancelPreparedKitPackageUnpack(
                    player,
                    receipt,
                    false,
                    "Player disconnected before the Kit package opened."
            );
            return;
        }
        if (!KitPackageUnpackJournal.sameContents(
                original, player.getInventory().getStorageContents())) {
            cancelPreparedKitPackageUnpack(
                    player,
                    receipt,
                    true,
                    "Your inventory changed before the package opened. Please try again."
            );
            return;
        }

        RuntimeException writeFailure = null;
        try {
            setKitPackageUnpackMarker(player, receipt.operationId());
            try {
                player.getInventory().setStorageContents(planned);
            } catch (RuntimeException ex) {
                writeFailure = ex;
            }
        } catch (RuntimeException ex) {
            quarantineKitPackageUnpack(
                    player, "could not start exact Kit-package inventory hand-off", ex);
            return;
        }
        if (!KitPackageUnpackJournal.sameContents(
                planned, player.getInventory().getStorageContents())) {
            restoreFailedKitPackageUnpack(
                    player, receipt, original, writeFailure);
            return;
        }

        CompletableFuture<KitPackageUnpackReceipt> appliedFuture = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.markKitPackageUnpackReceiptApplied(
                        receipt.operationId(), now())));
        RuntimeException finalWriteFailure = writeFailure;
        appliedFuture.whenComplete((applied, throwable) -> runMain(() -> {
            if (throwable != null || applied == null
                    || applied.state() != KitPackageUnpackReceipt.State.APPLIED) {
                reconcileKitPackageUnpackApplied(
                        player, receipt, finalWriteFailure, throwable);
                return;
            }
            finishAppliedKitPackageUnpack(player, applied, finalWriteFailure);
        }));
    }

    private void reconcileKitPackageUnpackApplied(
            Player player,
            KitPackageUnpackReceipt receipt,
            RuntimeException writeFailure,
            Throwable appliedFailure
    ) {
        CompletableFuture<KitPackageUnpackReceipt> lookupFuture = supplyStorage(repo ->
                repo.kitPackageUnpackReceipt(receipt.operationId()));
        lookupFuture.whenComplete((stored, lookupFailure) -> runMain(() -> {
            if (lookupFailure != null || stored == null
                    || stored.state() != KitPackageUnpackReceipt.State.APPLIED) {
                Throwable failure = lookupFailure != null ? lookupFailure : appliedFailure;
                if (failure == null) {
                    failure = new IllegalStateException(
                            "Kit-package receipt did not reach APPLIED");
                } else if (appliedFailure != null && failure != appliedFailure) {
                    failure.addSuppressed(appliedFailure);
                }
                if (writeFailure != null) {
                    failure.addSuppressed(writeFailure);
                }
                quarantineKitPackageUnpack(
                        player,
                        "could not reconcile Kit-package APPLIED acknowledgement",
                        failure
                );
                return;
            }
            if (appliedFailure != null) {
                logFailure("reconciled lost Kit-package APPLIED acknowledgement", appliedFailure);
            }
            finishAppliedKitPackageUnpack(player, stored, writeFailure);
        }));
    }

    private void finishAppliedKitPackageUnpack(
            Player player,
            KitPackageUnpackReceipt receipt,
            RuntimeException writeFailure
    ) {
        if (!sameConnectedPlayer(player)) {
            quarantineKitPackageUnpack(
                    player,
                    "player session changed before Kit-package player data persisted",
                    writeFailure
            );
            return;
        }
        try {
            player.saveData();
        } catch (RuntimeException ex) {
            if (writeFailure != null) {
                ex.addSuppressed(writeFailure);
            }
            quarantineKitPackageUnpack(
                    player, "could not persist APPLIED Kit-package player data", ex);
            return;
        }
        provisionalKitPackageUnpackOperations.put(
                player.getUniqueId(), receipt.operationId());
        if (MutationBoundaryHolds.held(
                plugin, MutationBoundary.KIT_PACKAGE_UNPACK_APPLIED, player, receipt.operationId(), null)) {
            return;
        }
        if (writeFailure != null) {
            logFailure(
                    "Kit-package inventory write threw after exact application",
                    writeFailure
            );
        }
        try {
            playKitClaimEffects(player);
            scheduleKitPackagePreviewCleanup(player);
        } catch (RuntimeException ex) {
            logFailure("publish applied Kit-package unpack effects", ex);
        } finally {
            releaseAtomicBenefitGate(player, true);
        }
    }

    private void restoreFailedKitPackageUnpack(
            Player player,
            KitPackageUnpackReceipt receipt,
            ItemStack[] original,
            RuntimeException writeFailure
    ) {
        RuntimeException failure = writeFailure;
        try {
            player.getInventory().setStorageContents(original);
        } catch (RuntimeException ex) {
            if (failure == null) {
                failure = ex;
            } else {
                failure.addSuppressed(ex);
            }
        }
        if (!KitPackageUnpackJournal.sameContents(
                original, player.getInventory().getStorageContents())) {
            quarantineKitPackageUnpack(
                    player,
                    "failed Kit-package write could not restore the exact original inventory",
                    failure
            );
            return;
        }
        clearKitPackageUnpackMarker(player);
        cancelPreparedKitPackageUnpack(
                player,
                receipt,
                true,
                "The Kit package could not open safely. Your original inventory was restored."
        );
        if (failure != null) {
            logFailure("restore failed Kit-package inventory hand-off", failure);
        }
    }

    private void cancelPreparedKitPackageUnpack(
            Player player,
            KitPackageUnpackReceipt receipt,
            boolean replayProgress,
            String playerMessage
    ) {
        CompletableFuture<KitPackageUnpackReceipt> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.cancelKitPackageUnpackReceipt(
                        receipt.operationId(), now())));
        future.whenComplete((cancelled, throwable) -> runMain(() -> {
            if (throwable != null || cancelled == null
                    || cancelled.state() != KitPackageUnpackReceipt.State.CANCELLED) {
                CompletableFuture<KitPackageUnpackReceipt> lookupFuture = supplyStorage(repo ->
                        repo.kitPackageUnpackReceipt(receipt.operationId()));
                lookupFuture.whenComplete((stored, lookupThrowable) -> runMain(() -> {
                    if (lookupThrowable == null && stored != null
                            && stored.state() == KitPackageUnpackReceipt.State.CANCELLED) {
                        if (throwable != null) {
                            logFailure(
                                    "reconciled lost Kit-package cancellation acknowledgement",
                                    throwable
                            );
                        }
                        finishCancelledKitPackageUnpack(
                                player, replayProgress, playerMessage);
                        return;
                    }
                    Throwable failure = lookupThrowable == null ? throwable : lookupThrowable;
                    if (failure == null) {
                        failure = new IllegalStateException(
                                "Kit-package receipt did not reach CANCELLED");
                    } else if (lookupThrowable != null && throwable != null
                            && lookupThrowable != throwable) {
                        lookupThrowable.addSuppressed(throwable);
                    }
                    quarantineKitPackageUnpack(
                            player, "could not cancel prepared Kit-package receipt", failure);
                }));
                return;
            }
            finishCancelledKitPackageUnpack(player, replayProgress, playerMessage);
        }));
    }

    private void finishCancelledKitPackageUnpack(
            Player player,
            boolean replayProgress,
            String playerMessage
    ) {
        clearKitPackageUnpackMarker(player);
        provisionalKitPackageUnpackOperations.remove(player.getUniqueId());
        releaseAtomicBenefitGate(player, replayProgress);
        if (sameConnectedPlayer(player) && playerMessage != null) {
            player.sendMessage(Component.text(playerMessage, NamedTextColor.YELLOW));
        }
    }

    private void openKitPackageInventory(
            Player player,
            ItemStack item,
            List<ItemStack> contents,
            int returnSlot,
            boolean returnOffHand
    ) {
        if (contents.isEmpty()) {
            return;
        }

        String guildId = kitPackageText(item, kitPackageGuildKey, "guild");
        String kitId = kitPackageText(item, kitPackageKitKey, "kit");
        String kitName = kitPackageKitName(guildId, kitId, item);
        String inventoryTitle = kitPackageInventoryTitle(kitName);

        KitPackageHolder holder = new KitPackageHolder(
                player.getUniqueId(),
                guildId,
                kitId,
                kitName,
                returnSlot,
                returnOffHand
        );
        Inventory inventory = Bukkit.createInventory(holder, kitPackageInventorySize(contents.size()), inventoryTitle);
        holder.setInventory(inventory);
        for (int slot = 0; slot < contents.size() && slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, contents.get(slot));
        }
        player.openInventory(inventory);
    }

    public boolean handleKitPackageClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof KitPackageHolder holder)) {
            return false;
        }
        if (!(event.getWhoClicked() instanceof Player player) || !holder.ownerUuid().equals(player.getUniqueId())) {
            event.setCancelled(true);
            return true;
        }

        int topSize = event.getView().getTopInventory().getSize();
        int rawSlot = event.getRawSlot();
        if (rawSlot < 0) {
            event.setCancelled(true);
            return true;
        }

        boolean topSlot = rawSlot < topSize;
        if (topSlot) {
            if (!isEmpty(event.getCursor()) || isBlockedKitPackageTopAction(event.getAction())) {
                event.setCancelled(true);
            }
            return true;
        }

        if (event.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY
                || isInventoryAction(event.getAction(), "HOTBAR_MOVE_AND_READD")
                || event.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
            event.setCancelled(true);
        }
        return true;
    }

    public boolean handleKitPackageBundleAction(InventoryClickEvent event) {
        if (!isBundleInventoryAction(event.getAction())) {
            return false;
        }
        if (!isKitPackage(event.getCurrentItem()) && !isKitPackage(event.getCursor())) {
            return false;
        }
        event.setCancelled(true);
        return true;
    }

    public boolean handleKitPackageDrag(InventoryDragEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof KitPackageHolder holder)) {
            return false;
        }
        if (!(event.getWhoClicked() instanceof Player player) || !holder.ownerUuid().equals(player.getUniqueId())) {
            event.setCancelled(true);
            return true;
        }
        int topSize = event.getView().getTopInventory().getSize();
        if (event.getRawSlots().stream().anyMatch(slot -> slot < topSize)) {
            event.setCancelled(true);
        }
        return true;
    }

    public void closeKitPackage(Player player, KitPackageHolder holder, Inventory inventory) {
        if (!holder.ownerUuid().equals(player.getUniqueId())) {
            return;
        }
        List<ItemStack> remaining = inventoryContents(inventory);
        if (remaining.isEmpty()) {
            return;
        }
        ItemStack packageItem = kitPackageItem(
                player,
                holder.guildId(),
                holder.kitId(),
                kitPackageLevel(holder.guildId(), holder.kitId()),
                holder.kitName(),
                remaining,
                1,
                1
        );
        if (returnKitPackageToOriginalSlot(player, holder, packageItem)) {
            scheduleKitPackagePreviewCleanup(player);
            return;
        }
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(packageItem);
        if (!overflow.isEmpty()) {
            overflow.values().forEach(stack -> player.getWorld().dropItemNaturally(player.getLocation(), stack));
            player.sendMessage(Component.text("Your remaining kit package dropped because your inventory was full.", NamedTextColor.YELLOW));
        }
        scheduleKitPackagePreviewCleanup(player);
    }

    private boolean isBlockedKitPackageTopAction(InventoryAction action) {
        if (isInventoryAction(action, "HOTBAR_MOVE_AND_READD") || isBundleInventoryAction(action)) {
            return true;
        }
        return switch (action) {
            case PLACE_ALL,
                 PLACE_SOME,
                 PLACE_ONE,
                 SWAP_WITH_CURSOR,
                 DROP_ALL_SLOT,
                 DROP_ONE_SLOT,
                 HOTBAR_SWAP,
                 CLONE_STACK,
                 COLLECT_TO_CURSOR,
                 UNKNOWN -> true;
            default -> false;
        };
    }

    private boolean isBundleInventoryAction(InventoryAction action) {
        return action != null && action.name().contains("BUNDLE");
    }

    private boolean isKitPackageOpenClick(InventoryClickEvent event) {
        return event.getClick().isRightClick() || isBundleInventoryAction(event.getAction());
    }

    private boolean isInventoryAction(InventoryAction action, String name) {
        return action != null && action.name().equals(name);
    }

    private boolean returnKitPackageToOriginalSlot(Player player, KitPackageHolder holder, ItemStack packageItem) {
        PlayerInventory inventory = player.getInventory();
        if (holder.returnOffHand()) {
            if (!isEmpty(inventory.getItemInOffHand())) {
                return false;
            }
            inventory.setItemInOffHand(packageItem);
            return true;
        }

        int slot = holder.returnSlot();
        if (slot < 0 || slot >= inventory.getSize() || !isEmpty(inventory.getItem(slot))) {
            return false;
        }
        inventory.setItem(slot, packageItem);
        return true;
    }

    private int heldKitPackageReturnSlot(Player player, EquipmentSlot hand) {
        if (hand == EquipmentSlot.OFF_HAND) {
            return -1;
        }
        return player.getInventory().getHeldItemSlot();
    }

    private void removeHeldKitPackage(Player player, EquipmentSlot hand) {
        if (hand == EquipmentSlot.OFF_HAND) {
            ItemStack offHand = player.getInventory().getItemInOffHand();
            player.getInventory().setItemInOffHand(decrementOne(offHand));
            return;
        }
        ItemStack mainHand = player.getInventory().getItemInMainHand();
        player.getInventory().setItemInMainHand(decrementOne(mainHand));
    }

    private ItemStack decrementOne(ItemStack item) {
        if (isEmpty(item) || item.getAmount() <= 1) {
            return null;
        }
        ItemStack remaining = item.clone();
        remaining.setAmount(remaining.getAmount() - 1);
        return remaining;
    }

    private String kitPackageText(ItemStack item, NamespacedKey key, String fallback) {
        if (key == null || item == null || !item.hasItemMeta()) {
            return fallback;
        }
        ItemMeta meta = item.getItemMeta();
        String value = meta == null ? null : meta.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        return value == null || value.isBlank() ? fallback : value;
    }

    private String kitPackageKitName(String guildId, String kitId, ItemStack item) {
        if (catalog != null && guildId != null && kitId != null) {
            String configuredName = catalog.guild(guildId)
                    .flatMap(guild -> guild.kit(kitId))
                    .map(KitDefinition::name)
                    .orElse("");
            if (!configuredName.isBlank()) {
                return configuredName;
            }
        }
        String protectedName = stripKitPackageSuffix(protectedKitItemName(item));
        return protectedName.isBlank() ? "Guild Kit" : protectedName;
    }

    private String stripKitPackageSuffix(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        String cleaned = name.strip().replaceFirst("\\s+\\d+/\\d+$", "");
        while (cleaned.endsWith(" Kit Package")) {
            cleaned = cleaned.substring(0, cleaned.length() - " Kit Package".length()).strip();
        }
        return cleaned;
    }

    private String kitPackageInventoryTitle(String kitName) {
        if (kitName == null || kitName.isBlank()) {
            return "Guild Kit";
        }
        return kitName.endsWith(" Kit") ? kitName : kitName + " Kit";
    }

    private List<ItemStack> kitPackageContents(ItemStack item) {
        if (!isKitPackage(item) || kitPackageContentsKey == null || !item.hasItemMeta()) {
            return List.of();
        }
        ItemMeta meta = item.getItemMeta();
        byte[] serialized = meta == null
                ? null
                : meta.getPersistentDataContainer().get(kitPackageContentsKey, PersistentDataType.BYTE_ARRAY);
        if (serialized == null || serialized.length == 0) {
            return List.of();
        }
        try {
            ItemStack[] items = ItemStack.deserializeItemsFromBytes(serialized);
            List<ItemStack> contents = new ArrayList<>();
            for (ItemStack stack : items) {
                if (!isEmpty(stack)) {
                    contents.add(stack.clone());
                }
            }
            return contents;
        } catch (RuntimeException ex) {
            if (plugin != null) {
                plugin.getLogger().log(Level.WARNING, "Could not read kit package contents", ex);
            }
            return List.of();
        }
    }

    private byte[] serializedItems(List<ItemStack> contents) {
        return ItemStack.serializeItemsAsBytes(contents.stream()
                .filter(stack -> !isEmpty(stack))
                .map(ItemStack::clone)
                .toArray(ItemStack[]::new));
    }

    private int kitPackageInventorySize(int stackCount) {
        int rows = Math.max(1, Math.min(6, (stackCount + 8) / 9));
        return rows * 9;
    }

    private List<ItemStack> inventoryContents(Inventory inventory) {
        List<ItemStack> contents = new ArrayList<>();
        for (ItemStack stack : inventory.getStorageContents()) {
            if (!isEmpty(stack)) {
                contents.add(stack.clone());
            }
        }
        return compactItemStacks(contents);
    }

    private boolean isEmpty(ItemStack item) {
        return item == null || isAirMaterial(item.getType()) || item.getAmount() <= 0;
    }

    private static boolean isAirMaterial(Material material) {
        return material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    public void openPlayerGuildMenu(Player player) {
        withPlayerData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild()) {
                openPlayerGuildMenu(player, data, Map.of());
                return;
            }

            GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
            if (guild == null) {
                messages.send(player, "unknown-guild");
                return;
            }
            LocalDate boostDate = serverDate();
            onMain(
                    supplyStorage(repo -> repo.boostUses(player.getUniqueId(), guild.id(), boostDate)),
                    "load guild boost uses",
                    boostUses -> openPlayerGuildMenu(player, data, boostUses)
            );
        });
    }

    private void openPlayerGuildMenu(Player player, PlayerData data, Map<String, Integer> boostUses) {
        PlayerGuildState state = data.state();
        PlayerGuildMenuHolder holder = new PlayerGuildMenuHolder(state.guildId());
        Inventory inventory = Bukkit.createInventory(holder, 54, "Guild");
        holder.setInventory(inventory);

        boolean scoreboardEnabled = taskScoreboardPreference(player.getUniqueId());
        setPlayerMenuItem(
                inventory,
                holder,
                8,
                PlayerGuildMenuHolder.Action.SCOREBOARD_TOGGLE,
                Material.WRITABLE_BOOK,
                "Assignment Sidebar",
                List.of(
                        "Shows active assignment progress.",
                        "Click this icon to toggle it."
                )
        );
        setPlayerStateMenuItem(
                inventory,
                holder,
                17,
                PlayerGuildMenuHolder.Action.SCOREBOARD_TOGGLE,
                scoreboardEnabled,
                stateName(scoreboardEnabled, "Assignment Sidebar"),
                List.of(
                        "Status: " + scoreboardState(scoreboardEnabled),
                        "Click to " + (scoreboardEnabled ? "hide" : "show") + "."
                )
        );

        if (!state.hasGuild()) {
            inventory.setItem(4, menuItem(Material.BARRIER, "No Guild", List.of(
                    "Talk to a guildmaster to join."
            )));
            player.openInventory(inventory);
            return;
        }

        GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
        if (guild == null) {
            messages.send(player, "unknown-guild");
            return;
        }

        boolean guildPrefixEnabled = guildPrefixPreference(player.getUniqueId());
        setPlayerMenuItem(
                inventory,
                holder,
                7,
                PlayerGuildMenuHolder.Action.GUILD_PREFIX_TOGGLE,
                Material.NAME_TAG,
                "Chat & Tab Prefix",
                List.of(
                        "Shows " + guildRank(guild, state.level()) + " before your name.",
                        "Also shown in Discord chat with DiscordSRV.",
                        "Click this icon to toggle it."
                )
        );
        setPlayerStateMenuItem(
                inventory,
                holder,
                16,
                PlayerGuildMenuHolder.Action.GUILD_PREFIX_TOGGLE,
                guildPrefixEnabled,
                stateName(guildPrefixEnabled, "Chat & Tab Prefix"),
                List.of(
                        "Status: " + prefixState(guildPrefixEnabled),
                        "Click to " + (guildPrefixEnabled ? "hide" : "show") + "."
                )
        );

        List<String> statusLore = progressionStatusLore(guild, state.xp(), state.level(), true);
        inventory.setItem(4, menuItem(guild.displayMaterial(), guild.name() + " Guild", statusLore));
        setPlayerMenuItem(inventory, holder, 0, PlayerGuildMenuHolder.Action.STATUS_CHAT, Material.SPYGLASS, "Status in Chat", List.of(
                "Prints your full Guild status in chat."
        ));
        setPlayerMenuItem(inventory, holder, 1, PlayerGuildMenuHolder.Action.TASKS_CHAT, Material.BOOK, "Assignments in Chat", List.of(
                "Prints active assignment details in chat."
        ));
        setPlayerMenuItem(inventory, holder, 2, PlayerGuildMenuHolder.Action.LEAVE, Material.OAK_DOOR, "Leave Guild", List.of(
                "Opens a confirmation screen."
        ));

        addBoostMenuItems(inventory, holder, guild, state, boostUses);

        List<KitDefinition> unlockedKits = guild.kitsByLevel().stream()
                .filter(kit -> state.level() >= kit.requiredLevel())
                .toList();
        if (unlockedKits.isEmpty()) {
            inventory.setItem(22, menuItem(Material.GRAY_BUNDLE, "No Kits Available", List.of(
                    "Reach higher Guild Levels to unlock Kits."
            )));
        } else {
            int slot = KIT_MENU_START_SLOT;
            for (KitDefinition kit : unlockedKits) {
                if (slot > KIT_MENU_END_SLOT) {
                    break;
                }
                Instant lastClaim = data.kitCooldowns().get(kit.id());
                Duration remaining = KitCooldown.remaining(lastClaim, kit.cooldown(), now());
                String status = remaining.isZero() ? "Ready to claim" : "Cooldown " + TimeFormatter.concise(remaining);
                inventory.setItem(slot, kitMenuItem(kit, status));
                holder.setKitId(slot, kit.id());
                slot++;
            }
        }

        addPassivePerkMenuItems(inventory, holder, guild, state, player.getUniqueId());

        player.openInventory(inventory);
    }

    public void openPlayerLeaveGuildConfirmation(Player player, String guildId) {
        withPlayerData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild() || !state.guildId().equals(guildId)) {
                messages.send(player, "no-guild");
                return;
            }
            GuildDefinition guild = catalog.guild(guildId).orElse(null);
            if (guild == null) {
                messages.send(player, "unknown-guild");
                return;
            }
            PlayerGuildMenuHolder holder = new PlayerGuildMenuHolder(guild.id());
            Inventory inventory = Bukkit.createInventory(holder, 27, "Leave " + guild.name() + " Guild?");
            holder.setInventory(inventory);
            inventory.setItem(4, menuItem(Material.REDSTONE_BLOCK, "Leave Guild Warning", List.of(
                    "Guild: " + guild.name() + " Guild",
                    "Leaving resets your Guild XP, Guild Level, and active assignments.",
                    "You will need to apply again to rejoin."
            )));
            setPlayerMenuItem(inventory, holder, 11, PlayerGuildMenuHolder.Action.CONFIRM_LEAVE, Material.RED_CONCRETE, "Yes, Leave Guild", List.of(
                    "Confirm and lose current guild progress."
            ));
            setPlayerMenuItem(inventory, holder, 15, PlayerGuildMenuHolder.Action.CANCEL_LEAVE, Material.LIME_CONCRETE, "No, Stay", List.of(
                    "Return to your guild menu."
            ));
            player.openInventory(inventory);
        });
    }

    private void addBoostMenuItems(
            Inventory inventory,
            PlayerGuildMenuHolder holder,
            GuildDefinition guild,
            PlayerGuildState state,
            Map<String, Integer> boostUses
    ) {
        List<BuffDefinition> boosts = activePotionBoosts(guild, state.level());
        if (boosts.isEmpty()) {
            inventory.setItem(13, menuItem(Material.GRAY_STAINED_GLASS_PANE, "No Boosts Available", List.of(
                    "Reach higher Guild Levels to unlock Boosts."
            )));
            return;
        }
        int slot = BOOST_MENU_START_SLOT;
        for (BuffDefinition boost : boosts) {
            if (slot > BOOST_MENU_END_SLOT) {
                break;
            }
            int used = Math.max(0, boostUses.getOrDefault(boost.key(), 0));
            int remaining = Math.max(0, boost.usesPerDay() - used);
            inventory.setItem(slot, boostMenuItem(boost, remaining));
            holder.setBoostKey(slot, boost.key());
            slot++;
        }
    }

    private void addPassivePerkMenuItems(
            Inventory inventory,
            PlayerGuildMenuHolder holder,
            GuildDefinition guild,
            PlayerGuildState state,
            UUID playerUuid
    ) {
        List<BuffDefinition> passivePerks = activePassivePerks(guild, state.level());
        if (passivePerks.isEmpty()) {
            inventory.setItem(PASSIVE_PERK_MENU_ICON_SLOTS[0], menuItem(Material.GRAY_STAINED_GLASS_PANE, "No Passive Perks Available", List.of(
                    "Reach higher Guild Levels to unlock Passive Perks."
            )));
            return;
        }
        for (int index = 0; index < passivePerks.size(); index++) {
            if (index >= PASSIVE_PERK_MENU_ICON_SLOTS.length) {
                break;
            }
            BuffDefinition passivePerk = passivePerks.get(index);
            boolean enabled = passivePerkPreference(playerUuid, guild.id(), passivePerk.key());
            int iconSlot = PASSIVE_PERK_MENU_ICON_SLOTS[index];
            int stateSlot = PASSIVE_PERK_MENU_STATE_SLOTS[index];
            inventory.setItem(iconSlot, passivePerkMenuItem(passivePerk, enabled));
            inventory.setItem(stateSlot, passivePerkStateMenuItem(passivePerk, enabled));
            holder.setPassivePerkKey(iconSlot, passivePerk.key());
            if (!enabled) {
                holder.setPassivePerkKey(stateSlot, passivePerk.key());
            }
        }
    }

    private List<BuffDefinition> activePotionBoosts(GuildDefinition guild, int level) {
        Map<String, BuffDefinition> boosts = new LinkedHashMap<>();
        for (BuffDefinition buff : guild.buffs()) {
            if (buff.type() != BuffType.POTION || level < buff.level()) {
                continue;
            }
            boosts.merge(buff.key(), buff, (current, candidate) ->
                    candidate.level() >= current.level() ? candidate : current);
        }
        return boosts.values().stream()
                .sorted(Comparator.comparingInt(BuffDefinition::level).thenComparing(BuffDefinition::key))
                .toList();
    }

    private List<BuffDefinition> activePassivePerks(GuildDefinition guild, int level) {
        Map<String, BuffDefinition> passivePerks = new LinkedHashMap<>();
        for (BuffDefinition buff : guild.buffs()) {
            if (buff.type() != BuffType.EVENT || level < buff.level()) {
                continue;
            }
            passivePerks.merge(buff.key(), buff, (current, candidate) ->
                    candidate.level() >= current.level() ? candidate : current);
        }
        return passivePerks.values().stream()
                .sorted(Comparator.comparingInt(BuffDefinition::level).thenComparing(BuffDefinition::key))
                .toList();
    }

    private List<String> boostLore(BuffDefinition boost, int remaining) {
        List<String> lore = new ArrayList<>();
        lore.add(remaining > 0 ? "Ready" : "No uses left today");
        lore.add("Duration: " + TimeFormatter.concise(boost.duration()));
        lore.add("Uses today: " + remaining + "/" + boost.usesPerDay());
        lore.add(remaining > 0 ? "Click to activate." : "Uses reset tomorrow.");
        return lore;
    }

    private ItemStack boostMenuItem(BuffDefinition boost, int remaining) {
        ItemStack item = menuItem(GuildMenuIconResolver.boostIcon(boost.key()), boostName(boost), boostLore(boost, remaining));
        if (remaining > 1 && item.getMaxStackSize() > 1) {
            item.setAmount(Math.min(remaining, item.getMaxStackSize()));
        }
        return item;
    }

    private ItemStack passivePerkMenuItem(BuffDefinition perk, boolean enabled) {
        List<String> lore = new ArrayList<>();
        lore.add("Status: " + passivePerkState(enabled));
        lore.add("Guild Level: " + roman(perk.level()));
        String detail = passivePerkDetail(perk.key(), perk.value());
        if (!detail.isBlank()) {
            lore.add(detail);
        }
        lore.add("Click to " + (enabled ? "disable" : "enable") + ".");
        ItemStack item = passivePerkIconItem(perk.key(), passivePerkName(perk), lore);
        return item;
    }

    private ItemStack passivePerkStateMenuItem(BuffDefinition perk, boolean enabled) {
        if (enabled) {
            return null;
        }
        return menuItem(stateMaterial(enabled), stateName(enabled, passivePerkName(perk)), List.of(
                "Status: " + passivePerkState(enabled),
                "Click to " + (enabled ? "disable" : "enable") + "."
        ));
    }

    private ItemStack progressionBoostItem(GuildDefinition guild, int level, String status, boolean unlocked) {
        List<BuffDefinition> boosts = guild.buffsAtLevel(level, BuffType.POTION);
        String label = boosts.size() == 1 ? "Boost" : "Boosts";
        List<String> lore = new ArrayList<>();
        lore.add(status);
        lore.add("Guild Level: " + roman(level));
        if (boosts.isEmpty()) {
            lore.add("No Boost unlocks at this Guild Level.");
            return menuItem(Material.GRAY_STAINED_GLASS_PANE, "Guild Level " + roman(level) + " " + label, lore);
        } else {
            boosts.stream()
                    .map(GuildLevelText::boostSummary)
                    .forEach(summary -> lore.add("- " + summary));
        }
        ItemStack item = menuItem(Material.POTION, "Guild Level " + roman(level) + " " + label, lore);
        decorateProgressionIcon(item, "Guild Level " + roman(level) + " " + label, unlocked);
        setGroupedIconAmount(item, boosts.size());
        return item;
    }

    private ItemStack progressionPassivePerkItem(GuildDefinition guild, int level, String status, boolean unlocked) {
        List<BuffDefinition> passivePerks = guild.buffsAtLevel(level, BuffType.EVENT);
        String label = passivePerks.size() == 1 ? "Passive Perk" : "Passive Perks";
        List<String> lore = new ArrayList<>();
        lore.add(status);
        lore.add("Guild Level: " + roman(level));
        if (passivePerks.isEmpty()) {
            lore.add("No Passive Perk unlocks at this Guild Level.");
            return menuItem(Material.GRAY_STAINED_GLASS_PANE, "Guild Level " + roman(level) + " " + label, lore);
        } else {
            passivePerks.stream()
                    .map(GuildLevelText::passivePerkSummary)
                    .forEach(summary -> lore.add("- " + summary));
        }
        ItemStack item = menuItem(Material.NETHER_STAR, "Guild Level " + roman(level) + " " + label, lore);
        decorateProgressionIcon(item, "Guild Level " + roman(level) + " " + label, unlocked);
        setGroupedIconAmount(item, passivePerks.size());
        return item;
    }

    private ItemStack passivePerkIconItem(String key, String name, List<String> lore) {
        ItemStack item = menuItem(GuildMenuIconResolver.passivePerkIcon(key), name, lore);
        if (!normalizePreferenceKey(key).equals("cave_hardened")) {
            return item;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta instanceof LeatherArmorMeta leatherArmorMeta) {
            leatherArmorMeta.setColor(Color.YELLOW);
            item.setItemMeta(leatherArmorMeta);
        }
        return item;
    }

    private void decorateProgressionIcon(ItemStack item, String name, boolean unlocked) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.displayName(Component.text((unlocked ? "Unlocked - " : "Locked - ") + name, unlocked ? NamedTextColor.GREEN : NamedTextColor.DARK_GRAY)
                .decoration(TextDecoration.ITALIC, false));
        meta.setEnchantmentGlintOverride(unlocked);
        item.setItemMeta(meta);
    }

    private void setGroupedIconAmount(ItemStack item, int count) {
        if (count > 1 && item.getMaxStackSize() > 1) {
            item.setAmount(Math.min(count, item.getMaxStackSize()));
        }
    }

    private Material stateMaterial(boolean active) {
        return GuildMenuIconResolver.stateIcon(active);
    }

    private String stateName(boolean active, String label) {
        return (active ? "Enabled - " : "Disabled - ") + label;
    }

    public void handleLeaderInteraction(Player player, String guildId) {
        GuildDefinition guild = catalog.guild(guildId).orElse(null);
        if (guild == null) {
            messages.send(player, "unknown-guild");
            return;
        }

        withPlayerData(player, data -> {
            PlayerGuildState state = data.state();
            GuildRules.JoinDecision decision = GuildRules.joinDecision(state.guildId(), guild.id());
            switch (decision) {
                case JOIN_NEW -> openVisitorMenu(player, guild);
                case SAME_GUILD -> {
                    boolean current = ensureAssignments(player, guild, true);
                    // A set that has run out and that nothing can replace is not counted as active.
                    openMemberMenu(player, guild, current ? data.assignments() : List.of());
                }
                case OTHER_GUILD -> openSwitchMenu(player, guild, state);
            }
        });
    }

    private void openVisitorMenu(Player player, GuildDefinition guild) {
        GuildMenuHolder holder = new GuildMenuHolder(guild.id());
        Inventory inventory = Bukkit.createInventory(holder, 27, guild.name() + " Guildmaster");
        holder.setInventory(inventory);
        inventory.setItem(4, menuItem(guild.displayMaterial(), guild.name() + " Guild", List.of(
                "Application cost: " + requirementSummary(guild.joinRequirements())
        )));
        setMenuItem(inventory, holder, 11, GuildMenuHolder.Action.APPLY, Material.WRITABLE_BOOK, "Apply to Join", List.of(
                "Pay the application cost and join this guild."
        ));
        setMenuItem(inventory, holder, 13, GuildMenuHolder.Action.PROGRESSION, Material.NETHER_STAR, "Guild Progression", List.of(
                "Preview Guild Levels, Kits, Boosts, and Passive Perks."
        ));
        setMenuItem(inventory, holder, 15, GuildMenuHolder.Action.SHOP, Material.CHEST, "Open Shop", List.of(
                "Browse this guild shop as a visitor."
        ));
        player.openInventory(inventory);
    }

    private void openMemberMenu(Player player, GuildDefinition guild, List<ActiveAssignment> assignments) {
        Instant now = now();
        long readyAssignments = assignments.stream()
                .filter(assignment -> AssignmentStatus.of(assignment, now) == AssignmentStatus.READY)
                .count();
        GuildMenuHolder holder = new GuildMenuHolder(guild.id());
        Inventory inventory = Bukkit.createInventory(holder, 27, guild.name() + " Guildmaster");
        holder.setInventory(inventory);
        setMenuItem(inventory, holder, 4, GuildMenuHolder.Action.STATUS, guild.displayMaterial(), guild.name() + " Status", List.of(
                "Click to view Guild Level and Guild XP."
        ));
        setMenuItem(inventory, holder, 10, GuildMenuHolder.Action.TURN_IN, Material.HOPPER, "Turn In Assignments", List.of(
                readyAssignments + " completed assignment(s) ready."
        ));
        setMenuItem(inventory, holder, 12, GuildMenuHolder.Action.SHOP, Material.CHEST, "Open Guild Shop", List.of(
                "Browse member prices."
        ));
        if (EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            setMenuItem(inventory, holder, 13, GuildMenuHolder.Action.WORKS, Material.STRUCTURE_BLOCK, "Guild Works", List.of(
                    "Donate materials and place this guild's buildings."
            ));
        } else {
            inventory.setItem(13, menuItem(Material.BARRIER, "Guild Works", List.of(
                    "Temporarily disabled while the building system is completed."
            )));
        }
        setMenuItem(inventory, holder, 14, GuildMenuHolder.Action.TASKS, Material.WRITABLE_BOOK, "View Assignments", List.of(
                assignments.size() + " active assignment(s)."
        ));
        setMenuItem(inventory, holder, 16, GuildMenuHolder.Action.PROGRESSION, Material.NETHER_STAR, "Guild Progression", List.of(
                "View Guild Levels, Kits, Boosts, and Passive Perks."
        ));
        setMenuItem(inventory, holder, 18, GuildMenuHolder.Action.LEAVE, Material.OAK_DOOR, "Leave Guild", List.of(
                "Opens a confirmation screen."
        ));
        setMenuItem(inventory, holder, 22, GuildMenuHolder.Action.CLOSE, Material.BARRIER, "Close", List.of(
                "Close this menu."
        ));
        player.openInventory(inventory);
    }

    private void openLeaveGuildConfirmation(Player player, String guildId) {
        withPlayerData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild() || !state.guildId().equals(guildId)) {
                messages.send(player, "no-guild");
                return;
            }
            GuildDefinition guild = catalog.guild(guildId).orElse(null);
            if (guild == null) {
                messages.send(player, "unknown-guild");
                return;
            }
            GuildMenuHolder holder = new GuildMenuHolder(guild.id());
            Inventory inventory = Bukkit.createInventory(holder, 27, "Leave " + guild.name() + " Guild?");
            holder.setInventory(inventory);
            inventory.setItem(4, menuItem(Material.REDSTONE_BLOCK, "Leave Guild Warning", List.of(
                    "Guild: " + guild.name() + " Guild",
                    "Leaving resets your Guild XP, Guild Level, and active assignments.",
                    "You will need to apply again to rejoin."
            )));
            setMenuItem(inventory, holder, 11, GuildMenuHolder.Action.CONFIRM_LEAVE, Material.RED_CONCRETE, "Yes, Leave Guild", List.of(
                    "Confirm and lose current guild progress."
            ));
            setMenuItem(inventory, holder, 15, GuildMenuHolder.Action.CANCEL_LEAVE, Material.LIME_CONCRETE, "No, Stay", List.of(
                    "Return to the guildmaster menu."
            ));
            player.openInventory(inventory);
        });
    }

    private void openSwitchMenu(Player player, GuildDefinition targetGuild, PlayerGuildState state) {
        GuildDefinition current = catalog.guild(state.guildId()).orElse(null);
        GuildMenuHolder holder = new GuildMenuHolder(targetGuild.id());
        Inventory inventory = Bukkit.createInventory(holder, 27, targetGuild.name() + " Guildmaster");
        holder.setInventory(inventory);
        inventory.setItem(4, menuItem(Material.REDSTONE_BLOCK, "Switch Guild Warning", List.of(
                "Current guild: " + (current == null ? state.guildId() : current.name()),
                "New guild: " + targetGuild.name(),
                "You can only belong to one guild.",
                "Switching resets all Guild XP, Guild Levels, and active assignments."
        )));
        setMenuItem(inventory, holder, 11, GuildMenuHolder.Action.SWITCH, Material.NETHER_STAR, "Switch to " + targetGuild.name(), List.of(
                "Application cost: " + requirementSummary(targetGuild.joinRequirements()),
                "Pay this cost and reset current guild progress."
        ));
        setMenuItem(inventory, holder, 13, GuildMenuHolder.Action.PROGRESSION, Material.ENCHANTED_BOOK, "Guild Progression", List.of(
                "Preview Guild Levels, Kits, Boosts, and Passive Perks."
        ));
        setMenuItem(inventory, holder, 15, GuildMenuHolder.Action.SHOP, Material.CHEST, "Open Shop", List.of(
                "Browse this guild shop as a visitor."
        ));
        player.openInventory(inventory);
    }

    private void setMenuItem(
            Inventory inventory,
            GuildMenuHolder holder,
            int slot,
            GuildMenuHolder.Action action,
            Material material,
            String name,
            List<String> lore
    ) {
        inventory.setItem(slot, menuItem(material, name, lore));
        holder.setAction(slot, action);
    }

    private void setPlayerMenuItem(
            Inventory inventory,
            PlayerGuildMenuHolder holder,
            int slot,
            PlayerGuildMenuHolder.Action action,
            Material material,
            String name,
            List<String> lore
    ) {
        inventory.setItem(slot, menuItem(material, name, lore));
        holder.setAction(slot, action);
    }

    private void setPlayerStateMenuItem(
            Inventory inventory,
            PlayerGuildMenuHolder holder,
            int slot,
            PlayerGuildMenuHolder.Action action,
            boolean active,
            String name,
            List<String> lore
    ) {
        if (active) {
            inventory.setItem(slot, null);
            return;
        }
        inventory.setItem(slot, menuItem(stateMaterial(false), name, lore));
        holder.setAction(slot, action);
    }

    private ItemStack menuItem(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(name, NamedTextColor.GOLD));
            meta.lore(lore.stream().map(line -> Component.text(line, NamedTextColor.GRAY)).toList());
            hideGuiItemDetails(meta);
            item.setItemMeta(meta);
        }
        return item;
    }

    private ItemStack kitMenuItem(KitDefinition kit, String status) {
        NamedTextColor levelColor = kitLevelColor(kit.requiredLevel());
        ItemStack item = new ItemStack(kitLevelBundleMaterial(kit.requiredLevel()));
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text("Guild Level " + roman(kit.requiredLevel()) + " - ", levelColor)
                    .append(Component.text(kit.name(), levelColor))
                    .decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            lore.add(Component.text(status, kitStatusColor(status)).decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text("Guild Level: " + roman(kit.requiredLevel()), levelColor)
                    .decoration(TextDecoration.ITALIC, false));
            kitLore(kit, status).stream()
                    .skip(1)
                    .map(line -> Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
                    .forEach(lore::add);
            meta.lore(lore);
            if (meta instanceof BundleMeta bundleMeta) {
                bundleMeta.setItems(kitMenuPreviewContents(kit));
            }
            hideGuiItemDetails(meta);
            meta.removeItemFlags(ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
            item.setItemMeta(meta);
        }
        return item;
    }

    private List<ItemStack> kitMenuPreviewContents(KitDefinition kit) {
        Map<String, Set<Material>> randomSelections = new HashMap<>();
        List<ItemStack> preview = new ArrayList<>();
        for (KitItemDefinition item : kit.items()) {
            if (preview.size() >= KIT_PACKAGE_PREVIEW_SLOTS) {
                break;
            }
            preview.addAll(kitMenuPreviewStacks(item, randomSelections, KIT_PACKAGE_PREVIEW_SLOTS - preview.size()));
        }
        List<ItemStack> previewContents = compactItemStacks(preview).stream()
                .limit(KIT_PACKAGE_PREVIEW_SLOTS)
                .collect(Collectors.toCollection(ArrayList::new));
        previewContents.forEach(stack -> tagKitPackagePreviewItem(stack, null, "kit-menu"));
        return previewContents;
    }

    private List<ItemStack> kitMenuPreviewStacks(
            KitItemDefinition item,
            Map<String, Set<Material>> randomSelections,
            int limit
    ) {
        if (limit <= 0) {
            return List.of();
        }
        if (item.lootTable() != null) {
            return kitMenuLootPreviewStacks(item, limit);
        }
        Material material = kitMenuPreviewMaterial(item, randomSelections);
        return kitMenuMaterialPreviewStacks(item, material, item.amount(), limit);
    }

    private List<ItemStack> kitMenuLootPreviewStacks(KitItemDefinition item, int limit) {
        List<Material> materials = item.lootTable().materials().stream()
                .filter(material -> !item.excludedMaterials().contains(material))
                .distinct()
                .limit(Math.max(1, Math.min(limit, item.amount())))
                .toList();
        if (materials.isEmpty()) {
            return List.of();
        }
        if (materials.size() == 1) {
            Material material = materials.getFirst();
            return kitMenuMaterialPreviewStacks(item, material, item.amount(), limit);
        }
        return materials.stream()
                .map(material -> kitMenuPreviewItem(item, material, 1))
                .toList();
    }

    private Material kitMenuPreviewMaterial(KitItemDefinition item, Map<String, Set<Material>> randomSelections) {
        if (item.randomMaterials().isEmpty()) {
            return item.material();
        }
        if (!item.randomNoRepeat() || item.randomGroup().isBlank()) {
            return item.randomMaterials().getFirst();
        }
        Set<Material> selected = randomSelections.computeIfAbsent(item.randomGroup(), ignored -> new HashSet<>());
        Material material = item.randomMaterials().stream()
                .filter(candidate -> !selected.contains(candidate))
                .findFirst()
                .orElse(item.randomMaterials().getFirst());
        selected.add(material);
        return material;
    }

    private List<ItemStack> kitMenuMaterialPreviewStacks(
            KitItemDefinition item,
            Material material,
            int amount,
            int limit
    ) {
        List<ItemStack> stacks = new ArrayList<>();
        int remaining = amount;
        int maxStackSize = Math.max(1, material.getMaxStackSize());
        while (remaining > 0 && stacks.size() < limit) {
            int stackAmount = Math.min(remaining, maxStackSize);
            stacks.add(kitMenuPreviewItem(item, material, stackAmount));
            remaining -= stackAmount;
        }
        return stacks;
    }

    private ItemStack kitMenuPreviewItem(KitItemDefinition item, Material material, int amount) {
        ItemStack stack = new ItemStack(material, amount);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        item.enchantments().forEach((name, level) -> {
            Enchantment enchantment = kitEnchantment(name);
            if (enchantment != null) {
                meta.addEnchant(enchantment, level, true);
            }
        });
        stack.setItemMeta(meta);
        return stack;
    }

    private Material kitLevelBundleMaterial(int level) {
        return switch (level) {
            case 1 -> Material.WHITE_BUNDLE;
            case 2 -> Material.LIME_BUNDLE;
            case 3 -> Material.LIGHT_BLUE_BUNDLE;
            case 4 -> Material.PURPLE_BUNDLE;
            case 5 -> Material.ORANGE_BUNDLE;
            default -> Material.BUNDLE;
        };
    }

    private NamedTextColor kitLevelColor(int level) {
        return switch (level) {
            case 1 -> NamedTextColor.WHITE;
            case 2 -> NamedTextColor.GREEN;
            case 3 -> NamedTextColor.AQUA;
            case 4 -> NamedTextColor.LIGHT_PURPLE;
            case 5 -> NamedTextColor.GOLD;
            default -> NamedTextColor.GRAY;
        };
    }

    private NamedTextColor kitStatusColor(String status) {
        if (status == null) {
            return NamedTextColor.GRAY;
        }
        String normalized = status.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("preview")) {
            return NamedTextColor.AQUA;
        }
        if (normalized.startsWith("locked")) {
            return NamedTextColor.RED;
        }
        if (normalized.startsWith("cooldown")) {
            return NamedTextColor.YELLOW;
        }
        return NamedTextColor.GREEN;
    }

    private void setProgressionConnector(Inventory inventory, int kitIndex, boolean unlocked) {
        if (kitIndex + 1 >= PROGRESSION_KIT_SLOTS.length) {
            return;
        }
        int fromSlot = PROGRESSION_KIT_SLOTS[kitIndex];
        int toSlot = PROGRESSION_KIT_SLOTS[kitIndex + 1];
        if (fromSlot / 9 != toSlot / 9 || toSlot - fromSlot != 2) {
            return;
        }
        inventory.setItem(fromSlot + 1, connectorItem(unlocked));
    }

    private ItemStack connectorItem(boolean unlocked) {
        ItemStack item = new ItemStack(unlocked ? Material.LIME_STAINED_GLASS_PANE : Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.empty());
            hideGuiItemDetails(meta);
            item.setItemMeta(meta);
        }
        return item;
    }

    public void handleGuildMenuAction(Player player, String guildId, GuildMenuHolder.Action action) {
        switch (action) {
            case APPLY -> applyToGuild(player, guildId);
            case SWITCH -> switchToGuild(player, guildId);
            case SHOP -> openShop(player, guildId);
            case WORKS -> {
                if (EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
                    openGuildWorks(player, guildId, 0);
                } else {
                    sendGuildWorksDisabled(player);
                }
            }
            case TURN_IN -> turnInAssignments(player);
            case STATUS -> showStatus(player);
            case TASKS -> showTasks(player);
            case PROGRESSION -> openGuildProgression(player, guildId);
            case LEAVE -> openLeaveGuildConfirmation(player, guildId);
            case CONFIRM_LEAVE -> leaveGuild(player);
            case CANCEL_LEAVE -> handleLeaderInteraction(player, guildId);
            case CLOSE -> player.closeInventory();
        }
    }

    private void applyToGuild(Player player, String guildId) {
        GuildDefinition guild = catalog.guild(guildId).orElse(null);
        if (guild == null) {
            messages.send(player, "unknown-guild");
            return;
        }

        withPlayerMutationData(player, data -> {
            UUID playerUuid = player.getUniqueId();
            if (!membershipMutationGate.tryBegin(playerUuid)) {
                sendMembershipMutationBusy(player);
                return;
            }
            PlayerGuildState state = data.state();
            if (state.hasGuild()) {
                membershipMutationGate.end(playerUuid);
                GuildDefinition current = catalog.guild(state.guildId()).orElse(null);
                player.sendMessage(Component.text("You already belong to "
                        + (current == null ? state.guildId() : current.name())
                        + ". Talk to another guildmaster to switch guilds.", NamedTextColor.YELLOW));
                return;
            }
            InventoryPaymentPlanner.PaymentPlan payment = InventoryPaymentPlanner.plan(
                    player.getInventory().getStorageContents(),
                    guild.joinRequirements()
            ).orElse(null);
            if (payment == null) {
                membershipMutationGate.end(playerUuid);
                sendMissingJoinRequirements(player, guild.joinRequirements(), "apply");
                return;
            }
            beginPlayerJoinOrSwitch(player, state, guild, MembershipMutation.Action.JOIN, payment);
        });
    }

    private void switchToGuild(Player player, String guildId) {
        GuildDefinition guild = catalog.guild(guildId).orElse(null);
        if (guild == null) {
            messages.send(player, "unknown-guild");
            return;
        }

        withPlayerMutationData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild()) {
                applyToGuild(player, guild.id());
                return;
            }
            if (state.guildId().equals(guild.id())) {
                handleLeaderInteraction(player, guild.id());
                return;
            }
            UUID playerUuid = player.getUniqueId();
            if (!membershipMutationGate.tryBegin(playerUuid)) {
                sendMembershipMutationBusy(player);
                return;
            }
            InventoryPaymentPlanner.PaymentPlan payment = InventoryPaymentPlanner.plan(
                    player.getInventory().getStorageContents(),
                    guild.joinRequirements()
            ).orElse(null);
            if (payment == null) {
                membershipMutationGate.end(playerUuid);
                sendMissingJoinRequirements(player, guild.joinRequirements(), "switch");
                return;
            }
            beginPlayerJoinOrSwitch(player, state, guild, MembershipMutation.Action.SWITCH, payment);
        });
    }

    public void leaveGuild(Player player) {
        withPlayerMutationData(player, data -> {
            UUID playerUuid = player.getUniqueId();
            if (!membershipMutationGate.tryBegin(playerUuid)) {
                player.sendMessage(Component.text("A guild membership change is already in progress.", NamedTextColor.YELLOW));
                return;
            }
            PlayerGuildState state = data.state();
            if (!state.hasGuild()) {
                membershipMutationGate.end(playerUuid);
                messages.send(player, "no-guild");
                return;
            }
            GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
            Instant leftAt = now();
            MembershipMutation mutation = MembershipMutation.leave(
                    UUID.randomUUID(),
                    playerUuid,
                    player.getName(),
                    state.guildId(),
                    leftAt
            );
            executeMembershipMutation(
                    mutation,
                    result -> completePlayerLeave(player, state, guild, result),
                    throwable -> failPlayerMembershipMutation(player, "leave guild", throwable)
            );
        });
    }

    public void turnInAssignments(Player player) {
        withPlayerMutationData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild()) {
                messages.send(player, "no-guild");
                return;
            }
            GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
            if (guild == null) {
                messages.send(player, "unknown-guild");
                return;
            }
            UUID playerUuid = player.getUniqueId();
            if (!membershipMutationGate.tryBegin(playerUuid)) {
                player.sendMessage(Component.text(
                        "Another guild change is already in progress. Please wait a moment.",
                        NamedTextColor.YELLOW
                ));
                return;
            }
            try {
                assignmentProgressBuffer.begin(playerUuid);
            } catch (RuntimeException ex) {
                assignmentProgressBuffer.end(playerUuid);
                membershipMutationGate.end(playerUuid);
                if (plugin != null) {
                    plugin.getLogger().log(Level.SEVERE, "Could not start Assignment progress buffering", ex);
                }
                player.sendMessage(Component.text(
                        "Could not start that assignment turn-in. Please try again.",
                        NamedTextColor.RED
                ));
                return;
            }
            beginAssignmentTurnIn(player, data, guild);
        });
    }

    private void beginAssignmentTurnIn(Player player, PlayerData data, GuildDefinition guild) {
        UUID operationId = UUID.randomUUID();
        Instant occurredAt = now();
        AssignmentDeliveryPlanner.DeliveryPlan deliveryPlan;
        AssignmentTurnInPreparation preparation;
        try {
            deliveryPlan = AssignmentDeliveryPlanner.plan(
                    player.getInventory().getStorageContents(),
                    data.assignments(),
                    occurredAt,
                    this::potionType,
                    this::isAssignmentDeliveryEligible
            );
            preparation = AssignmentTurnInPreparation.prepare(
                    operationId,
                    data.state(),
                    guild,
                    catalog,
                    data.assignments(),
                    data.assignmentStreak(),
                    deliveryPlan,
                    assignmentStockCredit(deliveryPlan.debit()),
                    occurredAt,
                    LocalDate.ofInstant(occurredAt, ZoneId.systemDefault())
            );
        } catch (RuntimeException ex) {
            failAssignmentTurnIn(player, "plan assignment turn-in", ex);
            return;
        }

        if (!preparation.mutation().hasInventoryDebit()) {
            if (!fireAssignmentTurnInPreflight(player, guild, preparation)) {
                releaseAssignmentTurnInGate(player, true);
                refreshTaskScoreboard(player, false);
                return;
            }
            submitDirectAssignmentTurnIn(player, guild, preparation);
            return;
        }

        CompletableFuture<AssignmentTurnInReceiptPrepareResult> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.prepareAssignmentTurnInReceipt(
                        preparation.mutation(), preparation.mutation().occurredAt())));
        future.whenComplete((result, throwable) -> runMain(() -> handleAssignmentTurnInPrepare(
                player, guild, preparation, result, throwable)));
    }

    private void submitDirectAssignmentTurnIn(
            Player player,
            GuildDefinition guild,
            AssignmentTurnInPreparation preparation
    ) {
        CompletableFuture<AssignmentTurnInResult> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.mutateAssignmentTurnIn(preparation.mutation())));
        future.whenComplete((result, throwable) -> runMain(() -> {
            if (throwable != null) {
                failAssignmentTurnIn(player, "commit assignment turn-in", throwable);
                return;
            }
            completeCommittedAssignmentTurnIn(player, guild, preparation, result);
        }));
    }

    private void handleAssignmentTurnInPrepare(
            Player player,
            GuildDefinition guild,
            AssignmentTurnInPreparation preparation,
            AssignmentTurnInReceiptPrepareResult result,
            Throwable throwable
    ) {
        if (throwable != null) {
            failAssignmentTurnIn(player, "prepare assignment turn-in", throwable);
            return;
        }
        boolean prepared = result != null
                && (result.outcome() == AssignmentTurnInReceiptPrepareResult.Outcome.PREPARED
                || result.outcome() == AssignmentTurnInReceiptPrepareResult.Outcome.REPLAYED)
                && result.receipt() != null
                && result.receipt().state() == AssignmentTurnInReceipt.State.PREPARED;
        if (!prepared) {
            releaseAssignmentTurnInGate(player, false);
            if (sameConnectedPlayer(player)) {
                reconcileMembershipState(player);
                player.sendMessage(Component.text(
                        result != null
                                && result.outcome() == AssignmentTurnInReceiptPrepareResult.Outcome.PLAYER_HAS_UNSETTLED
                                ? "A previous assignment delivery is still being recovered. Please reconnect."
                                : "Your assignments changed before the turn-in was reserved. Please try again.",
                        NamedTextColor.RED
                ));
            }
            return;
        }
        AssignmentTurnInReceipt receipt = result.receipt();
        if (!sameConnectedPlayer(player)) {
            cancelPreparedAssignmentTurnIn(player, receipt.operationId(), null);
            return;
        }
        if (!fireAssignmentTurnInPreflight(player, guild, preparation)) {
            cancelPreparedAssignmentTurnIn(player, receipt.operationId(), null);
            return;
        }
        if (MutationBoundaryHolds.held(
                plugin, MutationBoundary.ASSIGNMENT_TURN_IN_PREPARED, player, receipt.operationId(), null)) {
            return;
        }
        beginApplyingAssignmentTurnIn(player, guild, preparation, receipt);
    }

    private boolean fireAssignmentTurnInPreflight(
            Player player,
            GuildDefinition guild,
            AssignmentTurnInPreparation preparation
    ) {
        if (preparation.completedAssignments().isEmpty()) {
            return true;
        }
        GuildAssignmentTurnInEvent event = new GuildAssignmentTurnInEvent(
                player,
                guild.id(),
                preparation.completedAssignments().stream().map(this::apiAssignmentSnapshot).toList(),
                preparation.totalXp(),
                plugin == null ? "EpicAI-Guilds" : plugin.getName()
        );
        try {
            Bukkit.getPluginManager().callEvent(event);
            return !event.isCancelled();
        } catch (RuntimeException ex) {
            if (plugin != null) {
                plugin.getLogger().log(Level.SEVERE, "Assignment turn-in preflight failed", ex);
            }
            return false;
        }
    }

    private void beginApplyingAssignmentTurnIn(
            Player player,
            GuildDefinition guild,
            AssignmentTurnInPreparation preparation,
            AssignmentTurnInReceipt receipt
    ) {
        CompletableFuture<AssignmentTurnInReceipt> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.markAssignmentTurnInReceiptApplying(
                        receipt.operationId(), now())));
        future.whenComplete((applying, throwable) -> runMain(() -> {
            if (throwable != null) {
                failPreparedAssignmentTurnIn(
                        player, receipt.operationId(), "start assignment inventory hand-off", throwable);
                return;
            }
            if (applying == null || applying.state() != AssignmentTurnInReceipt.State.APPLYING) {
                failPreparedAssignmentTurnIn(
                        player,
                        receipt.operationId(),
                        "start assignment inventory hand-off",
                        new IllegalStateException("assignment receipt did not enter APPLYING")
                );
                return;
            }
            applyAssignmentTurnInInventory(player, guild, preparation, applying);
        }));
    }

    private void applyAssignmentTurnInInventory(
            Player player,
            GuildDefinition guild,
            AssignmentTurnInPreparation preparation,
            AssignmentTurnInReceipt receipt
    ) {
        if (!sameConnectedPlayer(player)) {
            cancelPreparedAssignmentTurnIn(player, receipt.operationId(), null);
            return;
        }
        ItemStack[] liveContents = player.getInventory().getStorageContents();
        AssignmentDeliveryPlanner.ApplicationResult application =
                preparation.deliveryPlan().apply(liveContents);
        if (!application.applied()) {
            cancelPreparedAssignmentTurnIn(player, receipt.operationId(), () -> {
                if (sameConnectedPlayer(player)) {
                    player.sendMessage(Component.text(
                            "Your inventory changed before delivery. Nothing was removed; please try again.",
                            NamedTextColor.YELLOW
                    ));
                }
            });
            return;
        }

        ItemStack[] originalContents = cloneStorageContents(liveContents);
        try {
            appendAssignmentTurnInMarker(player, receipt.operationId());
            player.getInventory().setStorageContents(application.updatedContents());
        } catch (RuntimeException ex) {
            boolean restored = false;
            try {
                player.getInventory().setStorageContents(originalContents);
                AssignmentTurnInMarker marker = assignmentTurnInMarker(player);
                if (!marker.malformed()) {
                    Set<UUID> rollbackMarker = new LinkedHashSet<>(marker.operationIds());
                    rollbackMarker.remove(receipt.operationId());
                    restoreAssignmentTurnInMarker(player, rollbackMarker);
                }
                restored = true;
            } catch (RuntimeException rollbackFailure) {
                ex.addSuppressed(rollbackFailure);
            }
            if (restored) {
                failPreparedAssignmentTurnIn(
                        player, receipt.operationId(), "apply assignment inventory debit", ex);
            } else {
                markAssignmentTurnInQuarantinedInPlayerData(player, receipt.operationId(), ex);
                quarantineAssignmentTurnIn(player, "could not roll back assignment inventory debit", ex);
            }
            return;
        }

        AssignmentTurnInReceipt debited;
        try {
            debited = retryStorageBoundary(() -> repository.markAssignmentTurnInReceiptDebited(
                    receipt.operationId(), now()));
        } catch (RuntimeException ex) {
            quarantineAssignmentTurnIn(player, "could not durably confirm assignment inventory debit", ex);
            return;
        }
        if (debited.state() != AssignmentTurnInReceipt.State.DEBITED
                && debited.state() != AssignmentTurnInReceipt.State.COMMITTED) {
            quarantineAssignmentTurnIn(player, "assignment receipt did not enter DEBITED", null);
            return;
        }
        savePlayerDataBestEffort(player, "persist assignment delivery debit");
        if (MutationBoundaryHolds.held(
                plugin, MutationBoundary.ASSIGNMENT_TURN_IN_DEBITED, player, receipt.operationId(), null)) {
            return;
        }
        finalizeLiveAssignmentTurnIn(player, guild, preparation, receipt.operationId());
    }

    private void finalizeLiveAssignmentTurnIn(
            Player player,
            GuildDefinition guild,
            AssignmentTurnInPreparation preparation,
            UUID operationId
    ) {
        CompletableFuture<AssignmentTurnInReceiptFinalizationResult> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.finalizeAssignmentTurnInReceipt(operationId, now())));
        future.whenComplete((finalization, throwable) -> runMain(() -> {
            if (throwable != null || finalization == null || !finalization.committed()
                    || finalization.turnInResult() == null) {
                quarantineAssignmentTurnIn(
                        player,
                        "could not finalize assignment turn-in",
                        throwable
                );
                return;
            }
            Set<UUID> provisional = new LinkedHashSet<>(provisionalAssignmentTurnInOperations
                    .getOrDefault(player.getUniqueId(), Set.of()));
            provisional.add(operationId);
            provisionalAssignmentTurnInOperations.put(player.getUniqueId(), provisional);
            completeCommittedAssignmentTurnIn(
                    player, guild, preparation, finalization.turnInResult());
        }));
    }

    private void completeCommittedAssignmentTurnIn(
            Player player,
            GuildDefinition guild,
            AssignmentTurnInPreparation preparation,
            AssignmentTurnInResult result
    ) {
        UUID playerUuid = player.getUniqueId();
        if (result == null) {
            failAssignmentTurnIn(
                    player, "read assignment turn-in result", new IllegalStateException("missing result"));
            return;
        }
        if (result.outcome() == AssignmentTurnInResult.Outcome.NOTHING_TO_DO) {
            if (sameConnectedPlayer(player)) {
                try {
                    ensureAssignments(player, guild, true);
                    refreshTaskScoreboard(player, false);
                    messages.send(player, "assignment-none-complete");
                } finally {
                    releaseAssignmentTurnInGate(player, true);
                }
            } else {
                releaseAssignmentTurnInGate(player, false);
            }
            return;
        }
        if (!result.committed()) {
            releaseAssignmentTurnInGate(player, false);
            if (sameConnectedPlayer(player)) {
                reconcileMembershipState(player);
                player.sendMessage(Component.text(
                        "Your assignments changed before the turn-in committed. Please try again.",
                        NamedTextColor.RED
                ));
            }
            return;
        }
        if (!sameConnectedPlayer(player)) {
            releaseAssignmentTurnInGate(player, false);
            return;
        }

        PlayerGuildState previousState = stateCache.get(playerUuid);
        if (previousState == null || !previousState.hasGuild()
                || !previousState.guildId().equals(result.playerState().guildId())) {
            releaseAssignmentTurnInGate(player, false);
            reconcileMembershipState(player);
            return;
        }
        assignmentCache.put(playerUuid, result.assignments());
        assignmentStreakCache.put(playerUuid, result.streak());
        try {
            cacheProgress(
                    player,
                    previousState,
                    result.playerState().xp(),
                    result.playerState().level(),
                    result.playerState().updatedAt(),
                    true
            );
            ensureAssignments(player, guild, true);
            refreshTaskScoreboard(player, false);

            List<ActiveAssignment> committedAssignments = result.assignments().stream()
                    .filter(assignment -> result.turnedInAssignmentIds().contains(assignment.id()))
                    .toList();
            if (!committedAssignments.isEmpty()) {
                Bukkit.getPluginManager().callEvent(new GuildAssignmentTurnInCommittedEvent(
                        player,
                        guild.id(),
                        committedAssignments.stream().map(this::apiAssignmentSnapshot).toList(),
                        result.totalXp(),
                        plugin == null ? "EpicAI-Guilds" : plugin.getName()
                ));
                messages.send(player, "assignment-turnin", Map.of(
                        "count", String.valueOf(committedAssignments.size()),
                        "xp", String.valueOf(result.totalXp()),
                        "task_xp", String.valueOf(result.taskXp()),
                        "completion_bonus", String.valueOf(result.completionBonus()),
                        "streak_bonus", String.valueOf(result.streakBonus()),
                        "streak_days", String.valueOf(result.streakDays()),
                        "streak_max", String.valueOf(catalog.assignmentStreakMaxDays())
                ));
            } else if (preparation.deliveredItems() > 0) {
                player.sendMessage(Component.text(
                        "Delivered " + preparation.deliveredItems()
                                + " item(s) toward your guild assignments. None are ready to turn in yet.",
                        NamedTextColor.YELLOW
                ));
            } else {
                messages.send(player, "assignment-none-complete");
            }
        } finally {
            releaseAssignmentTurnInGate(player, true);
        }
    }

    private void cancelPreparedAssignmentTurnIn(Player player, UUID operationId, Runnable afterCancel) {
        CompletableFuture<AssignmentTurnInReceipt> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.cancelAssignmentTurnInReceipt(operationId, now())));
        future.whenComplete((ignored, throwable) -> runMain(() -> {
            if (throwable != null) {
                quarantineAssignmentTurnIn(
                        player, "could not cancel untouched assignment turn-in receipt", throwable);
                return;
            }
            releaseAssignmentTurnInGate(player, true);
            if (afterCancel != null) {
                afterCancel.run();
            }
        }));
    }

    private void failPreparedAssignmentTurnIn(
            Player player,
            UUID operationId,
            String operation,
            Throwable throwable
    ) {
        cancelPreparedAssignmentTurnIn(player, operationId, () -> {
            if (sameConnectedPlayer(player)) {
                player.sendMessage(Component.text(
                        "Could not start that assignment turn-in. Nothing was removed.",
                        NamedTextColor.RED
                ));
            }
            logFailure(operation, throwable);
        });
    }

    private void failAssignmentTurnIn(Player player, String operation, Throwable throwable) {
        releaseAssignmentTurnInGate(player, false);
        if (sameConnectedPlayer(player)) {
            reconcileMembershipState(player);
            player.sendMessage(Component.text(
                    "Could not confirm that assignment turn-in. Please try again.",
                    NamedTextColor.RED
            ));
        }
        logFailure(operation, throwable);
    }

    private void releaseAssignmentTurnInGate(Player player, boolean replayProgress) {
        releaseBufferedPlayerMutation(
                player.getUniqueId(),
                player,
                replayProgress
                        ? AtomicBenefitOrchestration.ReplayMode.CURRENT_SESSION
                        : AtomicBenefitOrchestration.ReplayMode.REPLACEMENT_SESSION_ONLY
        );
    }

    private boolean beginAtomicBenefitGate(Player player) {
        UUID playerUuid = player.getUniqueId();
        if (!membershipMutationGate.tryBegin(playerUuid)) {
            return false;
        }
        try {
            assignmentProgressBuffer.begin(playerUuid);
            return true;
        } catch (RuntimeException ex) {
            assignmentProgressBuffer.end(playerUuid);
            membershipMutationGate.end(playerUuid);
            logFailure("start atomic benefit progress buffering", ex);
            return false;
        }
    }

    private void releaseAtomicBenefitGate(Player player, boolean replayProgress) {
        releaseBufferedPlayerMutation(
                player.getUniqueId(),
                player,
                replayProgress
                        ? AtomicBenefitOrchestration.ReplayMode.CURRENT_SESSION
                        : AtomicBenefitOrchestration.ReplayMode.NONE
        );
    }

    private void cancelAtomicBenefitBeforeApply(
            Player player,
            UUID operationId,
            Consumer<TrustedResult<Void>> afterCancelled
    ) {
        CompletableFuture<AtomicBenefitReceipt> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.cancelAtomicBenefitReceipt(operationId, now())));
        future.whenComplete((ignored, throwable) -> runMain(() -> {
            AtomicBenefitOrchestration.finishCancellation(
                    throwable,
                    () -> releaseAtomicBenefitGate(player, true),
                    () -> quarantineAtomicBenefit(
                            player,
                            "could not cancel an unapplied atomic benefit",
                            throwable
                    ),
                    cancellationAction -> {
                        if (afterCancelled == null) {
                            return;
                        }
                        if (cancellationAction
                                == AtomicBenefitOrchestration.CancellationAction
                                .QUARANTINE_AND_REPORT_RECOVERY_REQUIRED) {
                            afterCancelled.accept(TrustedResult.fail(
                                    "recovery_required",
                                    "Atomic benefit recovery requires operator review."
                            ));
                        } else {
                            afterCancelled.accept(TrustedResult.ok(
                                    "cancelled",
                                    "Atomic guild action was cancelled.",
                                    null
                            ));
                        }
                    }
            );
        }));
    }

    private void failAtomicBenefitBeforeApply(
            Player player,
            UUID operationId,
            String operation,
            Throwable throwable,
            Consumer<TrustedResult<Void>> completion
    ) {
        cancelAtomicBenefitBeforeApply(player, operationId, cancellation -> {
            if (!cancellation.success()) {
                completion.accept(cancellation);
                return;
            }
            if (throwable != null) {
                logFailure(operation, throwable);
            }
            completion.accept(TrustedResult.fail("storage_error", "Could not start that atomic guild action."));
        });
    }

    void reconcileAtomicBenefitPrepareAcknowledgement(
            Player player,
            AtomicBenefitOrchestration.PrepareIntent intent,
            String operation,
            Throwable prepareFailure,
            Consumer<AtomicBenefitReceipt> continuePrepared,
            Consumer<AtomicBenefitReceipt> completeReplay,
            Runnable reportStorageError,
            Runnable reportOperationConflict,
            Runnable reportRecoveryRequired
    ) {
        if (prepareFailure != null) {
            logFailure(operation, prepareFailure);
        }
        CompletableFuture<AtomicBenefitReceipt> lookupFuture = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.atomicBenefitReceipt(intent.operationId())));
        lookupFuture.whenComplete((receipt, lookupFailure) -> runMain(() -> {
            AtomicBenefitOrchestration.PrepareAcknowledgementAction action =
                    AtomicBenefitOrchestration.prepareAcknowledgementAction(
                            intent, receipt, lookupFailure);
            switch (action) {
                case CONTINUE_PREPARED -> continuePrepared.accept(receipt);
                case COMPLETE_REPLAY -> {
                    releaseAtomicBenefitGate(player, true);
                    completeReplay.accept(receipt);
                }
                case RELEASE_STORAGE_ERROR -> {
                    releaseAtomicBenefitGate(player, true);
                    reportStorageError.run();
                }
                case RELEASE_OPERATION_ID_CONFLICT -> {
                    releaseAtomicBenefitGate(player, true);
                    reportOperationConflict.run();
                }
                case QUARANTINE_RECOVERY_REQUIRED -> {
                    quarantineAtomicBenefit(
                            player,
                            "could not reconcile a lost atomic benefit prepare acknowledgement",
                            lookupFailure
                    );
                    reportRecoveryRequired.run();
                }
            }
        }));
    }

    private String pluginSource() {
        return plugin == null ? "EpicAI-Guilds" : plugin.getName();
    }

    private void scheduleBufferedAssignmentProgressReplay(UUID playerUuid) {
        if (plugin == null) {
            return;
        }
        try {
            // Membership callbacks often release their gate immediately before
            // publishing the committed cache. Run on the next tick so replay
            // observes that publication or an already-reserved fresh hydration.
            mainThread.nextTurn(() -> {
                if (membershipMutationGate.isActive(playerUuid)) {
                    // Another direct membership mutation may have claimed the
                    // player between the original idle boundary and this tick.
                    // Re-arm the observer so the buffered batch cannot become
                    // stranded behind that newer owner.
                    membershipMutationGate.runAfterIdle(
                            playerUuid,
                            () -> scheduleBufferedAssignmentProgressReplay(playerUuid),
                            failure -> logFailure(
                                    "reschedule Assignment progress after player mutation",
                                    failure
                            )
                    );
                    return;
                }
                if (hydrationGate.isActive(playerUuid)) {
                    return;
                }
                Player current = Bukkit.getPlayer(playerUuid);
                if (current != null && sameConnectedPlayer(current)) {
                    replayAssignmentProgressAfterHydration(current);
                }
            });
        } catch (RuntimeException ex) {
            logFailure("schedule buffered Assignment progress replay", ex);
        }
    }

    private void replayAssignmentProgressAfterHydration(Player player) {
        if (pendingAssignmentProgressRecoveries.containsKey(player.getUniqueId())) {
            resumePendingAssignmentProgressRecovery(player);
            return;
        }
        replayBufferedAssignmentProgress(player);
    }

    /**
     * Resolves an Assignment-progress write whose final storage acknowledgement
     * was lost. The original operation UUID is retried before any raw gameplay
     * event is replayed, so a commit that actually succeeded cannot be counted
     * twice.
     */
    private void resumePendingAssignmentProgressRecovery(Player player) {
        UUID playerUuid = player.getUniqueId();
        if (membershipMutationGate.isActive(playerUuid)
                || hydrationGate.isActive(playerUuid)
                || plugin != null && !sameConnectedPlayer(player)
                || !stateCache.containsKey(playerUuid)
                || !assignmentCache.containsKey(playerUuid)) {
            return;
        }
        PendingAssignmentProgressRecovery recovery =
                pendingAssignmentProgressRecoveries.remove(playerUuid);
        if (recovery == null) {
            replayBufferedAssignmentProgress(player);
            return;
        }
        if (!tryBeginBufferedPlayerMutation(playerUuid)) {
            pendingAssignmentProgressRecoveries.putIfAbsent(playerUuid, recovery);
            return;
        }
        submitAssignmentProgressMutation(
                recovery.mutation(),
                result -> {
                    if (result == null) {
                        retainFailedAssignmentProgressRecovery(
                                player,
                                recovery,
                                new IllegalStateException(
                                        "Assignment progress recovery returned no result")
                        );
                        return;
                    }
                    List<ActiveAssignment> resolvedAssignments =
                            List.copyOf(result.assignments());
                    assignmentCache.put(playerUuid, resolvedAssignments);
                    if (!result.committed()) {
                        // The repository proved the original UUID did not commit,
                        // so it is now safe to derive a fresh mutation from the
                        // gameplay event and the authoritative Assignment rows.
                        assignmentProgressBuffer.bufferIfActive(
                                playerUuid, recovery.progress());
                    } else if (sameConnectedPlayer(player)) {
                        try {
                            refreshTaskScoreboard(player, false);
                        } catch (RuntimeException ex) {
                            logFailure("publish recovered Assignment progress", ex);
                        }
                    }
                    releaseBufferedPlayerMutation(playerUuid, player, true);
                },
                throwable -> retainFailedAssignmentProgressRecovery(
                        player, recovery, throwable)
        );
    }

    private void retainFailedAssignmentProgressRecovery(
            Player player,
            PendingAssignmentProgressRecovery recovery,
            Throwable throwable
    ) {
        UUID playerUuid = player.getUniqueId();
        pendingAssignmentProgressRecoveries.putIfAbsent(playerUuid, recovery);
        releaseBufferedPlayerMutation(
                playerUuid,
                player,
                AtomicBenefitOrchestration.ReplayMode.NONE
        );
        try {
            // Do not immediately warm again: a persistent mutation fault would
            // otherwise create an unbounded hydrate/retry loop. The next player
            // request or fresh join will retry the exact operation UUID.
            clearPlayerCaches(playerUuid);
        } catch (RuntimeException cleanupFailure) {
            throwable.addSuppressed(cleanupFailure);
        }
        if (sameConnectedPlayer(player)) {
            player.sendMessage(Component.text(
                    "Assignment progress recovery is waiting for storage. Your progress will be retried safely.",
                    NamedTextColor.RED
            ));
        }
        logFailure("resolve ambiguous Assignment progress", throwable);
    }

    private void replayBufferedAssignmentProgress(Player player) {
        UUID playerUuid = player.getUniqueId();
        if (pendingAssignmentProgressRecoveries.containsKey(playerUuid)
                || !assignmentProgressBuffer.hasPending(playerUuid)
                || membershipMutationGate.isActive(playerUuid)
                || hydrationGate.isActive(playerUuid)
                || !sameConnectedPlayer(player)
                || !stateCache.containsKey(playerUuid)
                || !assignmentCache.containsKey(playerUuid)) {
            return;
        }
        for (AssignmentProgressBuffer.Progress progress : assignmentProgressBuffer.drain(playerUuid)) {
            recordProgress(
                    player,
                    progress.type(),
                    progress.material(),
                    progress.entityType(),
                    progress.biome(),
                    progress.enchantments(),
                    progress.potionType(),
                    progress.amount()
            );
        }
    }

    public void openGuildWorks(Player player, String guildId, int page) {
        if (!EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            sendGuildWorksDisabled(player);
            return;
        }
        withPlayerData(player, playerData -> {
            PlayerGuildState state = playerData.state();
            if (!state.hasGuild() || !state.guildId().equals(guildId)) {
                messages.send(player, "no-guild");
                return;
            }
            GuildDefinition guild = catalog.guild(guildId).orElse(null);
            if (guild == null) {
                messages.send(player, "unknown-guild");
                return;
            }
            if (guild.works().isEmpty()) {
                player.sendMessage(Component.text("This guild has no Guild Works configured yet.", NamedTextColor.YELLOW));
                return;
            }
            onMain(
                    supplyStorage(repo -> new GuildWorksData(repo.guildWorkDonations(guild.id()), repo.guildWorkPlacements(guild.id()))),
                    "load Guild Works",
                    worksData -> {
                        workPlacementCache.put(guild.id(), worksData.placements());
                        openGuildWorksInventory(player, guild, worksData, page);
                    }
            );
        });
    }

    private void openGuildWorksInventory(Player player, GuildDefinition guild, GuildWorksData worksData, int requestedPage) {
        int totalPages = Math.max(1, (int) Math.ceil(guild.works().size() / (double) WORKS_PAGE_SIZE));
        int page = Math.max(0, Math.min(requestedPage, totalPages - 1));
        GuildWorksHolder holder = new GuildWorksHolder(guild.id(), page);
        Inventory inventory = Bukkit.createInventory(holder, WORKS_INVENTORY_SLOTS, guild.name() + " Guild Works " + (page + 1) + "/" + totalPages);
        holder.setInventory(inventory);
        Map<String, GuildWorkPlacement> placements = placementMap(worksData.placements());
        int placedCount = (int) guild.works().stream()
                .filter(work -> placements.containsKey(work.id()))
                .count();
        boolean fullyBuilt = placedCount >= guild.works().size();
        int start = page * WORKS_PAGE_SIZE;
        int end = Math.min(guild.works().size(), start + WORKS_PAGE_SIZE);
        for (int index = start; index < end; index++) {
            GuildWorkDefinition work = guild.works().get(index);
            int slot = index - start;
            inventory.setItem(slot, guildWorkMenuItem(work, worksData.donations().getOrDefault(work.id(), Map.of()), placements.containsKey(work.id())));
            holder.setWorkId(slot, work.id());
        }
        if (page > 0) {
            inventory.setItem(WORKS_PREVIOUS_SLOT, navigationItem(Material.ARROW, "Previous Page", "Page " + page));
            holder.setAction(WORKS_PREVIOUS_SLOT, GuildWorksHolder.Action.PREVIOUS_PAGE);
        }
        inventory.setItem(WORKS_BACK_SLOT, menuItem(
                fullyBuilt ? Material.EMERALD_BLOCK : Material.BOOK,
                fullyBuilt ? "Guild Fully Built" : "Back to Guildmaster",
                List.of(placedCount + "/" + guild.works().size() + " Guild Works placed.")
        ));
        holder.setAction(WORKS_BACK_SLOT, GuildWorksHolder.Action.BACK);
        if (page + 1 < totalPages) {
            inventory.setItem(WORKS_NEXT_SLOT, navigationItem(Material.ARROW, "Next Page", "Page " + (page + 2)));
            holder.setAction(WORKS_NEXT_SLOT, GuildWorksHolder.Action.NEXT_PAGE);
        }
        player.openInventory(inventory);
    }

    private ItemStack guildWorkMenuItem(GuildWorkDefinition work, Map<Material, Integer> donations, boolean placed) {
        List<ItemAmount> missing = missingWorkRequirements(work, donations);
        boolean complete = missing.isEmpty();
        List<String> lore = new ArrayList<>();
        lore.add("Status: " + (placed ? "placed" : complete ? "ready to place" : "needs materials"));
        lore.add("Schematic: " + work.schematicPath());
        if (work.perk() != null) {
            lore.add("Area perk: " + prettyWorkPerk(work.perk()));
        }
        lore.add("Materials:");
        int shown = 0;
        for (ItemAmount requirement : work.requirements()) {
            int donated = Math.min(requirement.amount(), donations.getOrDefault(requirement.material(), 0));
            lore.add("- " + prettyMaterial(requirement.material()) + ": " + donated + "/" + requirement.amount());
            shown++;
            if (shown >= 8 && work.requirements().size() > shown) {
                lore.add("+" + (work.requirements().size() - shown) + " more material(s)");
                break;
            }
        }
        if (!placed) {
            lore.add(complete ? "Click to start placement preview." : "Click to donate matching inventory items.");
        }
        return menuItem(work.displayMaterial(), work.name(), lore);
    }

    public void handleGuildWorkClick(Player player, String guildId, String workId, int page) {
        if (!EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            sendGuildWorksDisabled(player);
            return;
        }
        withPlayerMutationData(player, playerData -> {
            PlayerGuildState state = playerData.state();
            if (!state.hasGuild() || !state.guildId().equals(guildId)) {
                messages.send(player, "no-guild");
                return;
            }
            GuildDefinition guild = catalog.guild(guildId).orElse(null);
            GuildWorkDefinition work = guild == null ? null : guildWork(guild, workId);
            if (guild == null || work == null) {
                messages.send(player, "unknown-guild");
                return;
            }
            onMain(
                    supplyStorage(repo -> new GuildWorkClickData(
                            repo.guildWorkDonations(guild.id(), work.id()),
                            repo.guildWorkPlacement(guild.id(), work.id())
                    )),
                    "load Guild Work",
                    clickData -> {
                        if (clickData.placement() != null) {
                            player.sendMessage(Component.text(work.name() + " has already been placed.", NamedTextColor.YELLOW));
                            openGuildWorks(player, guild.id(), page);
                            return;
                        }
                        List<ItemAmount> missing = missingWorkRequirements(work, clickData.donations());
                        if (missing.isEmpty()) {
                            startGuildWorkPlacement(player, guild, work);
                            return;
                        }
                        donateGuildWorkMaterials(player, guild, work, missing, page);
                    }
            );
        });
    }

    private void donateGuildWorkMaterials(Player player, GuildDefinition guild, GuildWorkDefinition work, List<ItemAmount> missing, int page) {
        List<ItemAmount> toDonate = new ArrayList<>();
        for (ItemAmount item : missing) {
            int available = countItems(player, Set.of(item.material()));
            if (available > 0) {
                toDonate.add(new ItemAmount(item.material(), Math.min(available, item.amount())));
            }
        }
        if (toDonate.isEmpty()) {
            player.sendMessage(Component.text("You do not have any needed materials for " + work.name() + ".", NamedTextColor.YELLOW));
            openGuildWorks(player, guild.id(), page);
            return;
        }
        List<ItemAmount> removed = removeItems(player, toDonate);
        if (removed.isEmpty()) {
            player.sendMessage(Component.text("No Guild Works materials were donated.", NamedTextColor.YELLOW));
            openGuildWorks(player, guild.id(), page);
            return;
        }
        runStorage(repo -> repo.addGuildWorkDonations(guild.id(), work.id(), removed, now()))
                .whenComplete((ignored, throwable) -> runMain(() -> {
                    if (throwable != null) {
                        removed.forEach(item -> giveItems(player, item.material(), item.amount()));
                        logFailure("add Guild Works donations", throwable);
                        player.sendMessage(Component.text("Could not save that Guild Works donation.", NamedTextColor.RED));
                        return;
                    }
                    int total = removed.stream().mapToInt(ItemAmount::amount).sum();
                    player.sendMessage(Component.text("Donated " + total + " item(s) to " + work.name() + ".", NamedTextColor.GREEN));
                    openGuildWorks(player, guild.id(), page);
                }));
    }

    private void startGuildWorkPlacement(Player player, GuildDefinition guild, GuildWorkDefinition work) {
        if (!EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            sendGuildWorksDisabled(player);
            return;
        }
        if (!guildWorkSchematicService.available()) {
            player.sendMessage(Component.text("WorldEdit or FastAsyncWorldEdit must be installed to place Guild Works schematics.", NamedTextColor.RED));
            return;
        }
        GuildWorkSchematicPreview preview;
        try {
            preview = guildWorkSchematicService.preview(work);
        } catch (GuildWorkSchematicException ex) {
            player.sendMessage(Component.text(ex.getMessage(), NamedTextColor.RED));
            return;
        }
        onMain(
                supplyStorage(repo -> repo.leadersByGuild(guild.id())),
                "load guild leader for Guild Works placement",
                leaders -> {
                    LeaderRecord leader = leaders.isEmpty() ? null : leaders.getLast();
                    Location anchor = leader == null ? null : leaderLocation(leader);
                    if (anchor == null) {
                        player.sendMessage(Component.text("Spawn this guildmaster before placing Guild Works.", NamedTextColor.RED));
                        return;
                    }
                    cleanupGuildWorkPlacement(player);
                    GuildWorkPlacementSession session = new GuildWorkPlacementSession(
                            guild.id(),
                            work.id(),
                            anchor,
                            preview,
                            0,
                            List.of(),
                            null,
                            0L
                    );
                    workPlacementSessions.put(player.getUniqueId(), session);
                    player.closeInventory();
                    refreshGuildWorkPlacement(player, null, true);
                    player.sendMessage(Component.text("Guild Works placement started. Right-click to move, left-click to rotate, sneak-right-click to place, drop/swap to cancel.", NamedTextColor.YELLOW));
                }
        );
    }

    private Location leaderLocation(LeaderRecord leader) {
        World world = Bukkit.getWorld(leader.worldName());
        if (world == null) {
            return null;
        }
        return new Location(world, leader.x(), leader.y(), leader.z(), leader.yaw(), leader.pitch());
    }

    public boolean handleGuildWorkPlacementInteract(Player player, Action action, Block clickedBlock) {
        if (!EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            cleanupGuildWorkPlacement(player);
            return false;
        }
        GuildWorkPlacementSession session = workPlacementSessions.get(player.getUniqueId());
        if (session == null) {
            return false;
        }
        if (action == Action.LEFT_CLICK_AIR || action == Action.LEFT_CLICK_BLOCK) {
            rotateGuildWorkPlacement(player);
            return true;
        }
        if (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK) {
            Location target = clickedBlock == null ? null : clickedBlock.getRelative(BlockFace.UP).getLocation();
            refreshGuildWorkPlacement(player, target, true);
            if (player.isSneaking()) {
                confirmGuildWorkPlacement(player);
            }
            return true;
        }
        return true;
    }

    public boolean handleGuildWorkPlacementCancel(Player player) {
        if (!EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            cleanupGuildWorkPlacement(player);
            return false;
        }
        if (!workPlacementSessions.containsKey(player.getUniqueId())) {
            return false;
        }
        cancelGuildWorkPlacement(player, true);
        return true;
    }

    public void handleGuildWorkPlacementQuit(Player player) {
        if (!EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            cleanupGuildWorkPlacement(player);
            return;
        }
        cancelGuildWorkPlacement(player, false);
    }

    public void refreshGuildWorkPlacement(Player player) {
        if (!EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            cleanupGuildWorkPlacement(player);
            return;
        }
        refreshGuildWorkPlacement(player, null, false);
    }

    private void rotateGuildWorkPlacement(Player player) {
        GuildWorkPlacementSession session = workPlacementSessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        workPlacementSessions.put(player.getUniqueId(), session.withRotation(session.rotation() + 90));
        refreshGuildWorkPlacement(player, session.origin(), true);
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.5F, 1.2F);
    }

    private void refreshGuildWorkPlacement(Player player, Location requestedOrigin, boolean force) {
        GuildWorkPlacementSession session = workPlacementSessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        long tick = Bukkit.getCurrentTick();
        if (!force && tick - session.lastPreviewTick() < WORK_PREVIEW_REFRESH_TICKS) {
            return;
        }
        Location origin = requestedOrigin == null ? placementTarget(player) : requestedOrigin;
        if (origin == null || origin.getWorld() == null) {
            player.sendActionBar(Component.text("Look at a block to preview this Guild Work.", NamedTextColor.YELLOW));
            return;
        }
        PlacementValidation validation = validateGuildWorkPlacement(session, origin);
        cleanupGuildWorkPreview(player, session.previewLocations());
        List<Location> previewLocations = previewLocations(origin, session.preview(), session.rotation());
        Material previewMaterial = validation.valid() ? Material.LIGHT_BLUE_STAINED_GLASS : Material.RED_STAINED_GLASS;
        for (Location location : previewLocations) {
            player.sendBlockChange(location, previewMaterial.createBlockData());
        }
        workPlacementSessions.put(player.getUniqueId(), session.withPreview(origin, previewLocations, tick));
        player.sendActionBar(Component.text(validation.message(), validation.valid() ? NamedTextColor.GREEN : NamedTextColor.RED));
    }

    private Location placementTarget(Player player) {
        Block target = player.getTargetBlockExact(32);
        if (target == null) {
            return player.getLocation().getBlock().getLocation();
        }
        return target.getRelative(BlockFace.UP).getLocation();
    }

    private List<Location> previewLocations(Location origin, GuildWorkSchematicPreview preview, int rotation) {
        List<GuildWorkBlockOffset> blocks = preview.blocks();
        int stride = Math.max(1, (int) Math.ceil(blocks.size() / (double) WORK_PREVIEW_MAX_FAKE_BLOCKS));
        ArrayList<Location> locations = new ArrayList<>();
        World world = origin.getWorld();
        for (int i = 0; i < blocks.size(); i += stride) {
            GuildWorkBlockOffset offset = blocks.get(i).rotate(rotation);
            locations.add(new Location(
                    world,
                    origin.getBlockX() + offset.x(),
                    origin.getBlockY() + offset.y(),
                    origin.getBlockZ() + offset.z()
            ));
        }
        return List.copyOf(locations);
    }

    private PlacementValidation validateGuildWorkPlacement(GuildWorkPlacementSession session, Location origin) {
        GuildWorkDefinition work = session.work(catalog);
        if (work == null) {
            return new PlacementValidation(false, "That Guild Work is no longer configured.");
        }
        if (origin.getWorld() == null || session.anchor().getWorld() == null || !origin.getWorld().equals(session.anchor().getWorld())) {
            return new PlacementValidation(false, "Place this Guild Work in the guildmaster's world.");
        }
        if (origin.distanceSquared(session.anchor()) > work.placementRadius() * work.placementRadius()) {
            return new PlacementValidation(false, "Too far from the guildmaster.");
        }
        World world = origin.getWorld();
        int minHeight = world.getMinHeight();
        int maxHeight = world.getMaxHeight();
        for (GuildWorkBlockOffset rawOffset : session.preview().blocks()) {
            GuildWorkBlockOffset offset = rawOffset.rotate(session.rotation());
            int x = origin.getBlockX() + offset.x();
            int y = origin.getBlockY() + offset.y();
            int z = origin.getBlockZ() + offset.z();
            if (y < minHeight || y >= maxHeight) {
                return new PlacementValidation(false, "Part of this Guild Work is outside world height.");
            }
            if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                return new PlacementValidation(false, "Move closer; every target chunk must be loaded.");
            }
            if (!world.getBlockAt(x, y, z).isEmpty()) {
                return new PlacementValidation(false, "Clear the target area first.");
            }
        }
        return new PlacementValidation(true, "Preview valid. Sneak-right-click to place.");
    }

    private void confirmGuildWorkPlacement(Player player) {
        GuildWorkPlacementSession session = workPlacementSessions.get(player.getUniqueId());
        if (session == null || session.origin() == null) {
            return;
        }
        GuildDefinition guild = catalog.guild(session.guildId()).orElse(null);
        GuildWorkDefinition work = guild == null ? null : guildWork(guild, session.workId());
        if (guild == null || work == null) {
            cancelGuildWorkPlacement(player, true);
            return;
        }
        PlacementValidation validation = validateGuildWorkPlacement(session, session.origin());
        if (!validation.valid()) {
            player.sendMessage(Component.text(validation.message(), NamedTextColor.RED));
            return;
        }
        Location origin = session.origin();
        Instant placedAt = now();
        UUID playerUuid = player.getUniqueId();
        onMain(
                supplyStorage(repo -> repo.placeGuildWork(
                        guild.id(),
                        work.id(),
                        origin.getWorld().getName(),
                        origin.getWorld().getKey().asString(),
                        origin.getBlockX(),
                        origin.getBlockY(),
                        origin.getBlockZ(),
                        session.rotation(),
                        playerUuid,
                        placedAt
                )),
                "save Guild Works placement",
                inserted -> {
                    if (!inserted) {
                        player.sendMessage(Component.text(work.name() + " has already been placed.", NamedTextColor.YELLOW));
                        cancelGuildWorkPlacement(player, false);
                        return;
                    }
                    try {
                        guildWorkSchematicService.paste(work, origin, session.rotation());
                    } catch (GuildWorkSchematicException ex) {
                        runStorage(repo -> repo.deleteGuildWorkPlacement(guild.id(), work.id()));
                        cleanupGuildWorkPlacement(player);
                        player.sendMessage(Component.text(ex.getMessage(), NamedTextColor.RED));
                        return;
                    }
                    GuildWorkPlacement placement = new GuildWorkPlacement(
                            guild.id(),
                            work.id(),
                            origin.getWorld().getName(),
                            origin.getWorld().getKey().asString(),
                            origin.getBlockX(),
                            origin.getBlockY(),
                            origin.getBlockZ(),
                            session.rotation(),
                            playerUuid,
                            placedAt
                    );
                    List<GuildWorkPlacement> updatedPlacements = new ArrayList<>(workPlacementCache.getOrDefault(guild.id(), List.of()));
                    updatedPlacements.removeIf(existing -> existing.workId().equals(work.id()));
                    updatedPlacements.add(placement);
                    workPlacementCache.put(guild.id(), List.copyOf(updatedPlacements));
                    cleanupGuildWorkPlacement(player);
                    player.playSound(origin, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8F, 1.0F);
                    Bukkit.broadcast(Component.text(player.getName(), NamedTextColor.GOLD)
                            .append(Component.text(" placed ", NamedTextColor.YELLOW))
                            .append(Component.text(work.name(), NamedTextColor.AQUA))
                            .append(Component.text(" for the " + guild.name() + " Guild.", NamedTextColor.YELLOW)));
                }
        );
    }

    private void cancelGuildWorkPlacement(Player player, boolean notify) {
        cleanupGuildWorkPlacement(player);
        if (notify) {
            player.sendMessage(Component.text("Guild Works placement cancelled.", NamedTextColor.YELLOW));
        }
    }

    private void cleanupGuildWorkPlacement(Player player) {
        GuildWorkPlacementSession session = workPlacementSessions.remove(player.getUniqueId());
        if (session != null) {
            cleanupGuildWorkPreview(player, session.previewLocations());
        }
    }

    private void cleanupGuildWorkPreview(Player player, List<Location> locations) {
        for (Location location : locations) {
            if (location.getWorld() != null) {
                player.sendBlockChange(location, location.getBlock().getBlockData());
            }
        }
    }

    public List<GuildWorkPerk> activeGuildWorkPerks(Player player, Location location, GuildWorkPerkType type) {
        if (!EpicAiGuildsFeatures.GUILD_WORKS_ENABLED) {
            return List.of();
        }
        if (player == null || location == null || type == null || catalog == null) {
            return List.of();
        }
        PlayerGuildState state = stateCache.get(player.getUniqueId());
        if (state == null || !state.hasGuild()) {
            return List.of();
        }
        GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
        if (guild == null || guild.works().isEmpty()) {
            return List.of();
        }
        List<GuildWorkPlacement> placements = cachedWorkPlacements(guild.id());
        if (placements.isEmpty()) {
            return List.of();
        }
        ArrayList<GuildWorkPerk> perks = new ArrayList<>();
        Map<String, GuildWorkDefinition> worksById = guild.works().stream()
                .collect(Collectors.toMap(GuildWorkDefinition::id, Function.identity(), (first, second) -> first));
        for (GuildWorkPlacement placement : placements) {
            GuildWorkDefinition work = worksById.get(placement.workId());
            GuildWorkPerk perk = work == null ? null : work.perk();
            if (perk == null || perk.type() != type || !sameWorld(location, placement)) {
                continue;
            }
            double dx = location.getX() - placement.x();
            double dy = location.getY() - placement.y();
            double dz = location.getZ() - placement.z();
            if ((dx * dx) + (dy * dy) + (dz * dz) <= perk.radius() * perk.radius()) {
                perks.add(perk);
            }
        }
        return List.copyOf(perks);
    }

    private List<GuildWorkPlacement> cachedWorkPlacements(String guildId) {
        List<GuildWorkPlacement> cached = workPlacementCache.get(guildId);
        if (cached != null) {
            return cached;
        }
        if (asyncMode()) {
            onMain(supplyStorage(repo -> repo.guildWorkPlacements(guildId)), "load Guild Works placements", placements ->
                    workPlacementCache.put(guildId, placements));
            workPlacementCache.put(guildId, List.of());
            return List.of();
        }
        List<GuildWorkPlacement> placements = repository.guildWorkPlacements(guildId);
        workPlacementCache.put(guildId, placements);
        return placements;
    }

    private boolean sameWorld(Location location, GuildWorkPlacement placement) {
        return location.getWorld() != null
                && (location.getWorld().getKey().asString().equals(placement.worldKey())
                || location.getWorld().getName().equals(placement.worldName()));
    }

    private Map<String, GuildWorkPlacement> placementMap(List<GuildWorkPlacement> placements) {
        Map<String, GuildWorkPlacement> map = new LinkedHashMap<>();
        for (GuildWorkPlacement placement : placements) {
            map.put(placement.workId(), placement);
        }
        return map;
    }

    private GuildWorkDefinition guildWork(GuildDefinition guild, String workId) {
        if (guild == null || workId == null) {
            return null;
        }
        String normalized = workId.toLowerCase(Locale.ROOT).replace('-', '_');
        return guild.works().stream()
                .filter(work -> work.id().equals(normalized))
                .findFirst()
                .orElse(null);
    }

    private List<ItemAmount> missingWorkRequirements(GuildWorkDefinition work, Map<Material, Integer> donations) {
        List<ItemAmount> missing = new ArrayList<>();
        for (ItemAmount requirement : work.requirements()) {
            int remaining = requirement.amount() - donations.getOrDefault(requirement.material(), 0);
            if (remaining > 0) {
                missing.add(new ItemAmount(requirement.material(), remaining));
            }
        }
        return List.copyOf(missing);
    }

    private String prettyWorkPerk(GuildWorkPerk perk) {
        String name = switch (perk.type()) {
            case SMELTING_BONUS -> "smelting bonus";
            case VANILLA_XP_BONUS -> "vanilla XP bonus";
            case ANIMAL_GROWTH -> "animal growth";
        };
        return name + " (" + wholeOrDecimal(perk.chancePercent()) + "% chance, " + wholeOrDecimal(perk.radius()) + " blocks)";
    }

    private void sendGuildWorksDisabled(Player player) {
        player.sendMessage(Component.text(EpicAiGuildsFeatures.GUILD_WORKS_DISABLED_MESSAGE, NamedTextColor.YELLOW));
    }

    public void openShop(Player player, String requestedGuildId) {
        openShopPage(player, requestedGuildId, 0);
    }

    public void openShopPage(Player player, String requestedGuildId, int page) {
        withPlayerData(player, data -> {
            String guildId = requestedGuildId == null || requestedGuildId.isBlank()
                    ? data.state().guildId()
                    : requestedGuildId.toLowerCase(Locale.ROOT);
            if (guildId == null || guildId.isBlank()) {
                player.sendMessage(Component.text("Choose a guild shop from a guildmaster first.", NamedTextColor.YELLOW));
                return;
            }
            GuildDefinition guild = catalog.guild(guildId).orElse(null);
            if (guild == null) {
                messages.send(player, "unknown-guild");
                return;
            }
            boolean member = data.state().hasGuild() && data.state().guildId().equals(guild.id());
            onMain(
                    supplyStorage(repo -> new ShopStock(repo.guildStock(guild.id()), repo.guildPotionStock(guild.id()))),
                    "load guild stock",
                    stock -> openShopInventory(player, guild, stock, member, page)
            );
        });
    }

    public void buyShopItem(Player player, String guildId, String stockKey) {
        buyShopItem(player, guildId, stockKey, 0);
    }

    public void buyShopItem(Player player, String guildId, String stockKey, int page) {
        GuildDefinition guild = catalog.guild(guildId).orElse(null);
        ShopStockKey key = shopStockKey(stockKey);
        if (guild == null || key == null || key.material().isAir()) {
            return;
        }
        withPlayerMutationData(player, data -> {
            if (!beginAtomicBenefitGate(player)) {
                player.sendMessage(Component.text(
                        "Another guild change is still being confirmed. Please wait a moment.",
                        NamedTextColor.YELLOW
                ));
                return;
            }
            boolean member = data.state().hasGuild() && data.state().guildId().equals(guild.id());
            CompletableFuture<ShopSelectionStock> future = supplyStorage(repo ->
                    shopSelectionStock(repo, guild.id(), key));
            future.whenComplete((stock, throwable) -> runMain(() -> {
                if (throwable != null || stock == null) {
                    releaseAtomicBenefitGate(player, true);
                    if (throwable != null) {
                        logFailure("load atomic guild stock quote", throwable);
                    }
                    if (sameConnectedPlayer(player)) {
                        player.sendMessage(Component.text(
                                "Could not confirm that Shop quote. Please try again.",
                                NamedTextColor.RED
                        ));
                    }
                    return;
                }
                ShopPricing pricing = shopPricing().orElse(null);
                if (pricing == null) {
                    releaseAtomicBenefitGate(player, true);
                    if (sameConnectedPlayer(player)) {
                        sendShopClosed(player);
                    }
                    return;
                }
                if (stock.potionType() == null) {
                    buyShopItem(pricing, player, guild, stock.material(), stock.amount(), member, page);
                } else {
                    buyPotionShopItem(pricing, player, guild, stock, member, page);
                }
            }));
        });
    }

    public int recalculateStoredLevels() {
        List<PlayerGuildState> changed = recalculateStoredLevels(repository, catalog, now());
        publishRecalculatedLevels(changed);
        return changed.size();
    }

    public void recalculateStoredLevelsAsync(Consumer<Integer> afterRecalculated) {
        GuildCatalog capturedCatalog = catalog;
        Instant capturedNow = now();
        onMain(
                supplyStorage(repo -> recalculateStoredLevels(repo, capturedCatalog, capturedNow)),
                "recalculate stored guild levels",
                changed -> {
                    publishRecalculatedLevels(changed);
                    afterRecalculated.accept(changed.size());
                }
        );
    }

    public void showStatus(Player player) {
        withPlayerData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild()) {
                messages.send(player, "no-guild");
                return;
            }
            GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
            if (guild == null) {
                messages.send(player, "unknown-guild");
                return;
            }
            Leveling.Progress progress = Leveling.progress(guild.levelThresholds(), state.xp(), state.level());
            player.sendMessage(Component.text("Guild: ", NamedTextColor.GOLD)
                    .append(Component.text(guild.name() + " Guild", NamedTextColor.WHITE)));
            player.sendMessage(Component.text("Rank: ", NamedTextColor.GOLD)
                    .append(Component.text(guildRank(guild, state.level()) + " (" + state.xp() + " Guild XP)", NamedTextColor.WHITE)));
            if (progress.maxLevelReached()) {
                player.sendMessage(Component.text("Progress: ", NamedTextColor.GOLD)
                        .append(Component.text("max Guild Level reached", NamedTextColor.WHITE)));
            } else {
                player.sendMessage(Component.text("Progress: ", NamedTextColor.GOLD)
                        .append(Component.text(progress.xpIntoLevel() + "/" + progress.levelSpanXp() + " Guild XP in " + guildRank(guild, state.level()), NamedTextColor.WHITE)));
                player.sendMessage(Component.text("Next Rank: ", NamedTextColor.GOLD)
                        .append(Component.text(progress.xpToNextLevel() + " Guild XP needed", NamedTextColor.WHITE)));
            }
        });
    }

    public void showTasks(Player player) {
        withPlayerData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild()) {
                messages.send(player, "no-guild");
                return;
            }
            List<ActiveAssignment> assignments = data.assignments();
            if (assignments.isEmpty()) {
                player.sendMessage(Component.text("Visit your guild leader to receive assignments.", NamedTextColor.YELLOW));
                return;
            }
            sendAssignments(player, assignments);
        });
    }

    public void showTaskScoreboardPreference(Player player) {
        withPlayerData(player, data -> {
            boolean enabled = taskScoreboardPreference(player.getUniqueId());
            player.sendMessage(Component.text("Task sidebar is " + scoreboardState(enabled)
                    + ". Use /guild to change it from the guild menu.", NamedTextColor.YELLOW));
        });
    }

    public void setTaskScoreboardPreference(Player player, boolean enabled) {
        withPlayerData(player, data -> applyTaskScoreboardPreference(player, enabled));
    }

    public void toggleTaskScoreboardPreference(Player player) {
        withPlayerData(player, data -> applyTaskScoreboardPreference(player, !taskScoreboardPreference(player.getUniqueId())));
    }

    public void toggleTaskScoreboardPreferenceFromMenu(Player player) {
        withPlayerData(player, data -> {
            applyTaskScoreboardPreference(
                    player,
                    !taskScoreboardPreference(player.getUniqueId()),
                    () -> openPlayerGuildMenu(player),
                    ignored -> {
                    }
            );
        });
    }

    public void toggleGuildPrefixPreferenceFromMenu(Player player) {
        withPlayerData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild()) {
                messages.send(player, "no-guild");
                return;
            }
            applyGuildPrefixPreference(
                    player,
                    !guildPrefixPreference(player.getUniqueId()),
                    () -> openPlayerGuildMenu(player),
                    ignored -> {
                    }
            );
        });
    }

    public void togglePassivePerkPreferenceFromMenu(Player player, String guildId, String perkKey) {
        withPlayerData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild() || !state.guildId().equals(guildId)) {
                messages.send(player, "no-guild");
                return;
            }
            GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
            if (guild == null) {
                messages.send(player, "unknown-guild");
                return;
            }
            BuffDefinition passivePerk = activePassivePerks(guild, state.level()).stream()
                    .filter(candidate -> candidate.key().equals(perkKey))
                    .findFirst()
                    .orElse(null);
            if (passivePerk == null) {
                player.sendMessage(Component.text("Your Guild Level is too low for that Passive Perk.", NamedTextColor.RED));
                openPlayerGuildMenu(player);
                return;
            }
            boolean enabled = !passivePerkPreference(player.getUniqueId(), guild.id(), passivePerk.key());
            applyPassivePerkPreference(
                    player,
                    guild.id(),
                    passivePerk.key(),
                    enabled,
                    () -> {
                        player.sendMessage(Component.text(
                                passivePerkName(passivePerk) + " is now "
                                        + passivePerkState(enabled) + ".",
                                NamedTextColor.GREEN
                        ));
                        openPlayerGuildMenu(player);
                    },
                    ignored -> {
                    }
            );
        });
    }

    public void activateBoostFromMenu(Player player, String guildId, String boostKey) {
        beginAtomicBoostUse(player, guildId, boostKey, pluginSource(), true, ignored -> {
        });
    }

    private void beginAtomicBoostUse(
            Player player,
            String expectedGuildId,
            String boostKey,
            String source,
            boolean interactive,
            Consumer<TrustedResult<Void>> completion
    ) {
        beginAtomicBoostUse(
                null,
                player,
                expectedGuildId,
                boostKey,
                source,
                interactive,
                completion
        );
    }

    private void beginAtomicBoostUse(
            UUID requestedOperationId,
            Player player,
            String expectedGuildId,
            String boostKey,
            String source,
            boolean interactive,
            Consumer<TrustedResult<Void>> completion
    ) {
        Consumer<TrustedResult<Void>> guardedCompletion =
                AtomicBenefitOrchestration.once(completion);
        withPlayerMutationData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild()
                    || expectedGuildId != null && !state.guildId().equals(expectedGuildId)) {
                failAtomicBoostUse(player, interactive, guardedCompletion, "no_guild", "Player is not in that guild.", "no-guild");
                return;
            }
            GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
            if (guild == null) {
                failAtomicBoostUse(player, interactive, guardedCompletion, "unknown_guild", "Stored guild is unavailable.", "unknown-guild");
                return;
            }
            BuffDefinition boost = activePotionBoosts(guild, state.level()).stream()
                    .filter(candidate -> candidate.key().equalsIgnoreCase(boostKey == null ? "" : boostKey))
                    .findFirst()
                    .orElse(null);
            if (boost == null) {
                failAtomicBoostUse(player, interactive, guardedCompletion, "boost_locked", "Guild Level is too low for that Boost.", "boost-locked");
                if (interactive && sameConnectedPlayer(player)) {
                    openPlayerGuildMenu(player);
                }
                return;
            }
            PotionEffectType effectType = potionEffect(boost.key());
            if (effectType == null) {
                if (plugin != null) {
                    plugin.getLogger().warning("Unknown potion effect in guild config: " + boost.key());
                }
                failAtomicBoostUse(player, interactive, guardedCompletion, "boost_unavailable", "Boost effect is unavailable.", "boost-unavailable");
                if (interactive && sameConnectedPlayer(player)) {
                    openPlayerGuildMenu(player);
                }
                return;
            }
            PotionEffect requested;
            try {
                requested = new PotionEffect(
                        effectType,
                        boostDurationTicks(boost.duration()),
                        boost.amplifier(),
                        true,
                        false,
                        true
                );
            } catch (RuntimeException ex) {
                logFailure("prepare Boost duration", ex);
                failAtomicBoostUse(player, interactive, guardedCompletion, "boost_unavailable", "Boost duration is invalid.", "boost-unavailable");
                return;
            }
            PotionEffect previous = player.getPotionEffect(effectType);
            if (BoostEffectPolicy.decide(previous, requested)
                    == BoostEffectPolicy.Decision.PRESERVE_CURRENT) {
                failAtomicBoostUse(
                        player,
                        interactive,
                        guardedCompletion,
                        "stronger_effect_active",
                        "A stronger or longer " + boostName(boost) + " effect is already active.",
                        null
                );
                return;
            }
            if (!beginAtomicBenefitGate(player)) {
                failAtomicBoostUse(player, interactive, guardedCompletion, "mutation_in_progress", "Another guild change is in progress.", null);
                return;
            }
            AtomicMutationPayloadCodec.PotionEffectSpec spec = new AtomicMutationPayloadCodec.PotionEffectSpec(
                    effectType.getKey(),
                    requested.getDuration(),
                    requested.getAmplifier(),
                    requested.isAmbient(),
                    requested.hasParticles(),
                    requested.hasIcon()
            );
            byte[] payload = AtomicMutationPayloadCodec.encodePotionEffect(spec);
            LocalDate useDate = serverDate();
            Instant usedAt = now();
            UUID operationId = AtomicBenefitOrchestration.resolveOperationId(
                    requestedOperationId, UUID::randomUUID);
            AtomicBenefitOrchestration.PrepareIntent prepareIntent =
                    new AtomicBenefitOrchestration.PrepareIntent(
                            operationId,
                            AtomicBenefitReceipt.Kind.BOOST_USE,
                            player.getUniqueId(),
                            guild.id(),
                            boost.key(),
                            null,
                            payload,
                            boost.level(),
                            0L,
                            useDate,
                            boost.usesPerDay(),
                            0,
                            0,
                            null,
                            usedAt
                    );
            CompletableFuture<AtomicBenefitReceiptPrepareResult> future = supplyStorage(repo ->
                    retryStorageBoundary(() -> repo.prepareBoostUseReceipt(
                            operationId,
                            player.getUniqueId(),
                            guild.id(),
                            boost.key(),
                            boost.level(),
                            useDate,
                            boost.usesPerDay(),
                            payload,
                            usedAt
                    )));
            future.whenComplete((result, throwable) -> runMain(() -> handleAtomicBoostPrepared(
                    player,
                    guild,
                    boost,
                    requested,
                    previous,
                    source,
                    interactive,
                    guardedCompletion,
                    prepareIntent,
                    result,
                    throwable
            )));
        }, failure -> guardedCompletion.accept(TrustedResult.fail(failure.code(), failure.message())));
    }

    private void handleAtomicBoostPrepared(
            Player player,
            GuildDefinition guild,
            BuffDefinition boost,
            PotionEffect requested,
            PotionEffect previous,
            String source,
            boolean interactive,
            Consumer<TrustedResult<Void>> completion,
            AtomicBenefitOrchestration.PrepareIntent prepareIntent,
            AtomicBenefitReceiptPrepareResult result,
            Throwable throwable
    ) {
        if (throwable != null || result == null) {
            reconcileAtomicBenefitPrepareAcknowledgement(
                    player,
                    prepareIntent,
                    "prepare atomic Boost use",
                    throwable,
                    recovered -> handleAtomicBoostPrepared(
                            player,
                            guild,
                            boost,
                            requested,
                            previous,
                            source,
                            interactive,
                            completion,
                            prepareIntent,
                            new AtomicBenefitReceiptPrepareResult(
                                    AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED,
                                    recovered
                            ),
                            null
                    ),
                    replay -> completeTrustedAtomicBenefitReplay(
                            "Boost use", replay, completion),
                    () -> failAtomicBoostUse(
                            player,
                            interactive,
                            completion,
                            "storage_error",
                            "Could not reserve that Boost use.",
                            null
                    ),
                    () -> failAtomicBoostUse(
                            player,
                            interactive,
                            completion,
                            "operation_id_conflict",
                            "That operation ID belongs to a different trusted request.",
                            null
                    ),
                    () -> completion.accept(TrustedResult.fail(
                            "recovery_required",
                            "Boost recovery requires operator review."
                    ))
            );
            return;
        }
        boolean prepared = result.receipt() != null
                && (result.outcome() == AtomicBenefitReceiptPrepareResult.Outcome.PREPARED
                || result.outcome() == AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED)
                && result.receipt().state() == AtomicBenefitReceipt.State.PREPARED;
        if (result.outcome() == AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED
                && result.receipt() != null
                && result.receipt().state() != AtomicBenefitReceipt.State.PREPARED) {
            releaseAtomicBenefitGate(player, true);
            completeTrustedAtomicBenefitReplay(
                    "Boost use", result.receipt(), completion);
            return;
        }
        if (!prepared) {
            releaseAtomicBenefitGate(player, true);
            if (result.outcome() == AtomicBenefitReceiptPrepareResult.Outcome.PRECONDITION_FAILED) {
                failAtomicBoostUse(player, interactive, completion, "boost_exhausted", "No Boost uses remain today.", "boost-exhausted");
            } else if (result.outcome()
                    == AtomicBenefitReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT) {
                failAtomicBoostUse(
                        player,
                        interactive,
                        completion,
                        "operation_id_conflict",
                        "That operation ID belongs to a different trusted request.",
                        null
                );
            } else {
                failAtomicBoostUse(player, interactive, completion, "mutation_in_progress", "Another guild mutation owns this player.", null);
            }
            if (interactive && sameConnectedPlayer(player)) {
                openPlayerGuildMenu(player);
            }
            return;
        }
        AtomicBenefitReceipt receipt = result.receipt();
        if (!sameConnectedPlayer(player)) {
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), cancellation ->
                    completion.accept(cancellation.success()
                            ? TrustedResult.fail(
                                    "player_disconnected",
                                    "Player disconnected before Boost application."
                            )
                            : cancellation));
            return;
        }
        if (!fireBoostUsePreflight(player, guild.id(), boost.key(), source)) {
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), cancellation ->
                    completion.accept(cancellation.success()
                            ? TrustedResult.fail("cancelled", "Boost use was cancelled.")
                            : cancellation));
            return;
        }
        if (MutationBoundaryHolds.held(
                plugin, MutationBoundary.ATOMIC_BENEFIT_PREPARED, player, receipt.operationId(), receipt.kind())) {
            return;
        }
        CompletableFuture<AtomicBenefitReceipt> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.markAtomicBenefitReceiptApplying(
                        receipt.operationId(), now())));
        future.whenComplete((applying, applyThrowable) -> runMain(() -> {
            if (applyThrowable != null || applying == null
                    || applying.state() != AtomicBenefitReceipt.State.APPLYING) {
                failAtomicBenefitBeforeApply(
                        player,
                        receipt.operationId(),
                        "start atomic Boost application",
                        applyThrowable,
                        completion
                );
                return;
            }
            applyAtomicBoost(player, guild, boost, requested, previous, source, interactive, completion, applying);
        }));
    }

    private void applyAtomicBoost(
            Player player,
            GuildDefinition guild,
            BuffDefinition boost,
            PotionEffect requested,
            PotionEffect previous,
            String source,
            boolean interactive,
            Consumer<TrustedResult<Void>> completion,
            AtomicBenefitReceipt receipt
    ) {
        if (!sameConnectedPlayer(player)) {
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), cancellation ->
                    completion.accept(cancellation.success()
                            ? TrustedResult.fail(
                                    "player_disconnected",
                                    "Player disconnected before Boost application."
                            )
                            : cancellation));
            return;
        }
        AtomicBenefitPlayerHandoff.BoostOutcome handoff;
        try {
            handoff = AtomicBenefitPlayerHandoff.applyBoost(
                    AtomicBenefitPlayerHandoff.BoostMode.ACTIVE_USE,
                    requested,
                    () -> player.getPotionEffect(requested.getType()),
                    (current, effect) -> BoostEffectPolicy.decide(current, effect)
                            == BoostEffectPolicy.Decision.APPLY,
                    BoostEffectPolicy::applied,
                    BoostEffectPolicy::sameEffectWithTickTolerance,
                    () -> setAtomicBenefitMarker(player, receipt.playerSequence()),
                    effect -> player.addPotionEffect(effect, true)
            );
        } catch (RuntimeException ex) {
            quarantineAtomicBenefit(player, "could not durably confirm atomic Boost effect", ex);
            completion.accept(TrustedResult.fail("recovery_required", "Boost recovery requires operator review."));
            return;
        }
        if (handoff == AtomicBenefitPlayerHandoff.BoostOutcome.BLOCKED_CURRENT) {
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), cancellation -> {
                if (!cancellation.success()) {
                    completion.accept(cancellation);
                    return;
                }
                failAtomicBoostUse(
                        player,
                        interactive,
                        completion,
                        "stronger_effect_active",
                        "A stronger or longer effect became active before this Boost applied.",
                        null
                );
            });
            return;
        }
        if (handoff == AtomicBenefitPlayerHandoff.BoostOutcome.REJECTED) {
            verifiedAtomicBenefitWatermarks.put(player.getUniqueId(), receipt.playerSequence());
            savePlayerDataBestEffort(player, "persist cancelled atomic Boost marker");
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), cancellation -> {
                if (!cancellation.success()) {
                    completion.accept(cancellation);
                    return;
                }
                failAtomicBoostUse(
                        player,
                        interactive,
                        completion,
                        "effect_rejected",
                        "Minecraft rejected that Boost effect.",
                        null
                );
            });
            return;
        }
        if (handoff == AtomicBenefitPlayerHandoff.BoostOutcome.AMBIGUOUS
                || handoff == AtomicBenefitPlayerHandoff.BoostOutcome.ALREADY_SATISFIED) {
            quarantineAtomicBenefit(
                    player,
                    "atomic Boost effect changed without a safe rollback proof",
                    null
            );
            completion.accept(TrustedResult.fail(
                    "recovery_required", "Boost recovery requires operator review."));
            return;
        }
        CompletableFuture<AtomicBenefitReceipt> appliedFuture = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.markAtomicBenefitReceiptApplied(
                        receipt.operationId(), now())));
        appliedFuture.whenComplete((applied, appliedThrowable) -> runMain(() -> {
            if (appliedThrowable != null || applied == null
                    || (applied.state() != AtomicBenefitReceipt.State.APPLIED
                    && applied.state() != AtomicBenefitReceipt.State.COMMITTED)) {
                quarantineAtomicBenefit(
                        player,
                        "could not durably confirm atomic Boost effect",
                        appliedThrowable
                );
                completion.accept(TrustedResult.fail(
                        "recovery_required", "Boost recovery requires operator review."));
                return;
            }
            persistAtomicBenefitPlayerData(
                    player,
                    applied,
                    "persist atomic Boost effect",
                    () -> sameConnectedPlayer(player),
                    ignored -> {
                        if (MutationBoundaryHolds.held(
                                plugin, MutationBoundary.ATOMIC_BENEFIT_APPLIED, player, receipt.operationId(), receipt.kind())) {
                            return;
                        }
                        commitAtomicBoostUse(
                                player, guild, boost, source, interactive, completion, receipt);
                    },
                    saveThrowable -> {
                        quarantineAtomicBenefit(
                                player,
                                "could not persist atomic Boost player data",
                                saveThrowable
                        );
                        completion.accept(TrustedResult.fail(
                                "recovery_required",
                                "Boost recovery requires operator review."
                        ));
                    }
            );
        }));
    }

    private void commitAtomicBoostUse(
            Player player,
            GuildDefinition guild,
            BuffDefinition boost,
            String source,
            boolean interactive,
            Consumer<TrustedResult<Void>> completion,
            AtomicBenefitReceipt receipt
    ) {
        CompletableFuture<AtomicBenefitReceiptCommitResult> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.commitAtomicBenefitReceipt(
                        receipt.operationId(), now())));
        future.whenComplete((commit, throwable) -> runMain(() -> {
            if (throwable != null || commit == null || !commit.committed()
                    || commit.receipt() == null || commit.receipt().resultCount() == null) {
                quarantineAtomicBenefit(player, "could not commit atomic Boost use", throwable);
                completion.accept(TrustedResult.fail("recovery_required", "Boost recovery requires operator review."));
                return;
            }
            AtomicBenefitOrchestration.TerminalAction terminalAction =
                    AtomicBenefitOrchestration.activeCommitAction(
                            commit.outcome(), commit.receipt().state());
            if (terminalAction == AtomicBenefitOrchestration.TerminalAction.RECOVERY_REQUIRED) {
                quarantineAtomicBenefit(player, "atomic Boost commit returned an invalid terminal state", null);
                completion.accept(TrustedResult.fail(
                        "recovery_required", "Boost recovery requires operator review."));
                return;
            }
            settleCommittedAtomicBenefitInSession(player, commit.receipt());
            int usesToday = commit.receipt().resultCount();
            try {
                if (terminalAction == AtomicBenefitOrchestration.TerminalAction.PUBLISH_AND_COMPLETE
                        && sameConnectedPlayer(player)) {
                    Bukkit.getPluginManager().callEvent(new GuildBoostUseCommittedEvent(
                            receipt.operationId(), player, guild.id(), boost.key(), usesToday, source));
                    if (interactive) {
                        messages.send(player, "boost-activated", Map.of(
                                "boost", boostName(boost),
                                "duration", TimeFormatter.concise(boost.duration()),
                                "remaining", String.valueOf(Math.max(0, boost.usesPerDay() - usesToday))
                        ));
                        openPlayerGuildMenu(player);
                    }
                }
            } catch (RuntimeException ex) {
                logFailure("publish committed atomic Boost use", ex);
            } finally {
                releaseAtomicBenefitGate(player, true);
                completion.accept(TrustedResult.ok("ok", "Activated Boost.", null));
            }
        }));
    }

    private boolean fireBoostUsePreflight(Player player, String guildId, String boostKey, String source) {
        if (plugin == null) {
            return true;
        }
        try {
            GuildBoostUseEvent event = new GuildBoostUseEvent(player, guildId, boostKey, source);
            Bukkit.getPluginManager().callEvent(event);
            return !event.isCancelled();
        } catch (RuntimeException ex) {
            logFailure("Boost use preflight", ex);
            return false;
        }
    }

    private int boostDurationTicks(Duration duration) {
        long ticks = Math.max(20L, Math.multiplyExact(duration.toSeconds(), 20L));
        return Math.toIntExact(Math.min(Integer.MAX_VALUE, ticks));
    }

    private void failAtomicBoostUse(
            Player player,
            boolean interactive,
            Consumer<TrustedResult<Void>> completion,
            String code,
            String message,
            String messageKey
    ) {
        if (interactive && sameConnectedPlayer(player)) {
            if (messageKey == null || messageKey.equals("boost-exhausted")) {
                if (messageKey != null) {
                    messages.send(player, messageKey, Map.of("boost", "that Boost"));
                } else {
                    player.sendMessage(Component.text(message, NamedTextColor.RED));
                }
            } else {
                messages.send(player, messageKey);
            }
        }
        completion.accept(TrustedResult.fail(code, message));
    }

    private PotionEffectType potionEffect(String key) {
        return Registry.EFFECT.get(NamespacedKey.minecraft(key.toLowerCase(Locale.ROOT)));
    }

    private LocalDate serverDate() {
        return LocalDate.ofInstant(now(), ZoneId.systemDefault());
    }

    public void showKits(Player player) {
        withPlayerData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild()) {
                messages.send(player, "no-guild");
                return;
            }
            GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
            if (guild == null) {
                messages.send(player, "unknown-guild");
                return;
            }
            player.sendMessage(Component.text("Guild kits:", NamedTextColor.GOLD));
            guild.kitsByLevel().forEach(kit -> {
                Instant lastClaim = data.kitCooldowns().get(kit.id());
                Duration remaining = KitCooldown.remaining(lastClaim, kit.cooldown(), now());
                String status = state.level() < kit.requiredLevel()
                        ? "locked until level " + roman(kit.requiredLevel())
                        : remaining.isZero() ? "ready" : "cooldown " + TimeFormatter.concise(remaining);
                player.sendMessage(Component.text("- " + kit.id() + ": " + kit.name() + " (" + status + ")", NamedTextColor.WHITE));
            });
        });
    }

    public List<String> cachedKitIds(Player player) {
        PlayerGuildState state = stateCache.get(player.getUniqueId());
        if (state == null || !state.hasGuild() || catalog == null) {
            return List.of();
        }
        GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
        if (guild == null) {
            return List.of();
        }
        return guild.kitsByLevel().stream().map(KitDefinition::id).toList();
    }

    public void openGuildProgression(Player player, String guildId) {
        withPlayerData(player, data -> {
            GuildDefinition guild = catalog.guild(guildId).orElse(null);
            if (guild == null) {
                messages.send(player, "unknown-guild");
                return;
            }
            PlayerGuildState state = data.state();
            boolean member = state.hasGuild() && state.guildId().equals(guildId);
            int progressionLevel = member ? state.level() : 0;
            int progressionXp = member ? state.xp() : 0;
            int displayLevel = member ? state.level() : Leveling.levelForXp(guild.levelThresholds(), 0);
            GuildProgressionHolder holder = new GuildProgressionHolder(guild.id());
            Inventory inventory = Bukkit.createInventory(holder, 54, guild.name() + " Progression");
            holder.setInventory(inventory);

            List<String> statusLore = progressionStatusLore(guild, progressionXp, displayLevel, member);
            inventory.setItem(4, menuItem(guild.displayMaterial(), guild.name() + " Progression", statusLore));

            List<KitDefinition> kits = guild.kitsByLevel();
            for (int index = 0; index < kits.size(); index++) {
                if (index >= PROGRESSION_KIT_SLOTS.length) {
                    break;
                }
                KitDefinition kit = kits.get(index);
                int slot = PROGRESSION_KIT_SLOTS[index];
                int requiredLevel = kit.requiredLevel();
                boolean unlocked = member && progressionLevel >= requiredLevel;
                String status = progressionUnlockStatus(member, progressionLevel, requiredLevel);
                inventory.setItem(slot, kitMenuItem(kit, status));
                inventory.setItem(
                        slot + PROGRESSION_BOOST_SLOT_OFFSET,
                        progressionBoostItem(guild, requiredLevel, status, unlocked)
                );
                inventory.setItem(
                        slot + PROGRESSION_PASSIVE_PERK_SLOT_OFFSET,
                        progressionPassivePerkItem(guild, requiredLevel, status, unlocked)
                );
                if (index + 1 < kits.size()) {
                    boolean nextUnlocked = member && progressionLevel >= kits.get(index + 1).requiredLevel();
                    setProgressionConnector(inventory, index, nextUnlocked);
                }
            }
            player.openInventory(inventory);
        });
    }

    List<String> progressionStatusLore(GuildDefinition guild, int xp, int level, boolean member) {
        List<String> statusLore = new ArrayList<>();
        if (!member) {
            statusLore.add("Preview Rank: " + guildRank(guild, level));
            statusLore.add("Guild XP: 0");
            int nextLevelXp = Leveling.xpForNextLevel(guild.levelThresholds(), 0);
            statusLore.add(nextLevelXp == 0
                    ? "Max Guild Level reached."
                    : nextLevelXp + " Guild XP to Guild Level "
                    + roman(nextGuildLevel(guild.levelThresholds(), level)) + " after joining.");
            statusLore.add("Join this guild to start earning progress.");
            return statusLore;
        }
        statusLore.add("Rank: " + guildRank(guild, level));
        statusLore.add("Guild XP: " + xp);
        int nextLevelXp = Leveling.xpForNextLevel(guild.levelThresholds(), xp);
        statusLore.add(nextLevelXp == 0 ? "Max Guild Level reached." : nextLevelXp + " Guild XP to next Guild Level.");
        return statusLore;
    }

    private int nextGuildLevel(Map<Integer, Integer> thresholds, int level) {
        return thresholds.keySet().stream()
                .filter(candidate -> candidate > level)
                .min(Comparator.naturalOrder())
                .orElse(level + 1);
    }

    String progressionUnlockStatus(boolean member, int level, int requiredLevel) {
        if (!member) {
            return "Preview: unlocks at Guild Level " + roman(requiredLevel);
        }
        return level < requiredLevel ? "Locked until Guild Level " + roman(requiredLevel) : "Unlocked";
    }

    public void claimKitFromMenu(Player player, String guildId, String kitId) {
        beginAtomicKitClaim(player, guildId, kitId, pluginSource(), true, ignored -> {
        });
    }

    public void claimKit(Player player, String kitId) {
        beginAtomicKitClaim(player, null, kitId, pluginSource(), true, ignored -> {
        });
    }

    private void beginAtomicKitClaim(
            Player player,
            String expectedGuildId,
            String kitId,
            String source,
            boolean interactive,
            Consumer<TrustedResult<Void>> completion
    ) {
        beginAtomicKitClaim(
                null,
                player,
                expectedGuildId,
                kitId,
                source,
                interactive,
                completion
        );
    }

    private void beginAtomicKitClaim(
            UUID requestedOperationId,
            Player player,
            String expectedGuildId,
            String kitId,
            String source,
            boolean interactive,
            Consumer<TrustedResult<Void>> completion
    ) {
        Consumer<TrustedResult<Void>> guardedCompletion =
                AtomicBenefitOrchestration.once(completion);
        withPlayerMutationData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild()
                    || expectedGuildId != null && !state.guildId().equals(expectedGuildId)) {
                failAtomicKitClaim(player, interactive, guardedCompletion, "no_guild", "Player is not in that guild.", "no-guild");
                return;
            }
            GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
            if (guild == null) {
                failAtomicKitClaim(player, interactive, guardedCompletion, "unknown_guild", "Stored guild is unavailable.", "unknown-guild");
                return;
            }
            KitDefinition kit = guild.kit(kitId == null ? "" : kitId.toLowerCase(Locale.ROOT)).orElse(null);
            if (kit == null) {
                failAtomicKitClaim(player, interactive, guardedCompletion, "unknown_kit", "Unknown Kit: " + kitId, "unknown-kit");
                return;
            }
            if (state.level() < kit.requiredLevel()) {
                failAtomicKitClaim(player, interactive, guardedCompletion, "kit_locked", "Guild Level is too low for that Kit.", "kit-locked");
                return;
            }
            Instant lastClaim = data.kitCooldowns().get(kit.id());
            Duration remaining = KitCooldown.remaining(lastClaim, kit.cooldown(), now());
            if (!remaining.isZero()) {
                if (interactive) {
                    messages.send(player, "kit-cooldown", Map.of("time", TimeFormatter.concise(remaining)));
                }
                guardedCompletion.accept(TrustedResult.fail("kit_cooldown", "Kit cooldown remaining: " + TimeFormatter.concise(remaining)));
                return;
            }
            if (!beginAtomicBenefitGate(player)) {
                failAtomicKitClaim(player, interactive, guardedCompletion, "mutation_in_progress", "Another guild change is in progress.", null);
                return;
            }
            Map<String, Set<Material>> randomSelections = new HashMap<>();
            List<ItemStack> kitStacks = new ArrayList<>();
            List<ItemStack> claimStacks;
            InventoryGrantPlanner.GrantPlan plan;
            byte[] payload;
            try {
                for (KitItemDefinition item : kit.items()) {
                    kitStacks.addAll(kitItemStacks(player, guild, kit, item, randomSelections));
                }
                claimStacks = kitClaimStacks(player, guild, kit, compactItemStacks(kitStacks));
                plan = InventoryGrantPlanner.plan(
                        player.getInventory().getStorageContents(), claimStacks).orElse(null);
                payload = plan == null ? null : AtomicMutationPayloadCodec.encodeItemStacks(plan.rewards());
            } catch (RuntimeException ex) {
                releaseAtomicBenefitGate(player, true);
                logFailure("plan atomic Kit claim", ex);
                failAtomicKitClaim(player, interactive, guardedCompletion, "kit_unavailable", "Could not prepare that Kit.", null);
                return;
            }
            if (plan == null) {
                releaseAtomicBenefitGate(player, true);
                failAtomicKitClaim(player, interactive, guardedCompletion, "inventory_full", "Player inventory does not have enough space.", "inventory-full");
                return;
            }
            Instant claimedAt = now();
            UUID operationId = AtomicBenefitOrchestration.resolveOperationId(
                    requestedOperationId, UUID::randomUUID);
            AtomicBenefitOrchestration.PrepareIntent prepareIntent =
                    new AtomicBenefitOrchestration.PrepareIntent(
                            operationId,
                            AtomicBenefitReceipt.Kind.KIT_CLAIM,
                            player.getUniqueId(),
                            guild.id(),
                            kit.id(),
                            null,
                            payload,
                            kit.requiredLevel(),
                            kit.cooldown().toSeconds(),
                            null,
                            0,
                            0,
                            0,
                            null,
                            claimedAt
                    );
            CompletableFuture<AtomicBenefitReceiptPrepareResult> future = supplyStorage(repo ->
                    retryStorageBoundary(() -> repo.prepareKitClaimReceipt(
                            operationId,
                            player.getUniqueId(),
                            guild.id(),
                            kit.id(),
                            kit.requiredLevel(),
                            kit.cooldown().toSeconds(),
                            payload,
                            claimedAt
                    )));
            future.whenComplete((result, throwable) -> runMain(() -> handleAtomicKitPrepared(
                    player,
                    guild,
                    kit,
                    source,
                    interactive,
                    guardedCompletion,
                    plan,
                    prepareIntent,
                    result,
                    throwable
            )));
        }, failure -> guardedCompletion.accept(TrustedResult.fail(failure.code(), failure.message())));
    }

    private void handleAtomicKitPrepared(
            Player player,
            GuildDefinition guild,
            KitDefinition kit,
            String source,
            boolean interactive,
            Consumer<TrustedResult<Void>> completion,
            InventoryGrantPlanner.GrantPlan plan,
            AtomicBenefitOrchestration.PrepareIntent prepareIntent,
            AtomicBenefitReceiptPrepareResult result,
            Throwable throwable
    ) {
        if (throwable != null || result == null) {
            reconcileAtomicBenefitPrepareAcknowledgement(
                    player,
                    prepareIntent,
                    "prepare atomic Kit claim",
                    throwable,
                    recovered -> handleAtomicKitPrepared(
                            player,
                            guild,
                            kit,
                            source,
                            interactive,
                            completion,
                            plan,
                            prepareIntent,
                            new AtomicBenefitReceiptPrepareResult(
                                    AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED,
                                    recovered
                            ),
                            null
                    ),
                    replay -> completeTrustedAtomicBenefitReplay(
                            "Kit claim", replay, completion),
                    () -> failAtomicKitClaim(
                            player,
                            interactive,
                            completion,
                            "storage_error",
                            "Could not reserve that Kit claim.",
                            null
                    ),
                    () -> failAtomicKitClaim(
                            player,
                            interactive,
                            completion,
                            "operation_id_conflict",
                            "That operation ID belongs to a different trusted request.",
                            null
                    ),
                    () -> completion.accept(TrustedResult.fail(
                            "recovery_required",
                            "Kit recovery requires operator review."
                    ))
            );
            return;
        }
        boolean prepared = result.receipt() != null
                && (result.outcome() == AtomicBenefitReceiptPrepareResult.Outcome.PREPARED
                || result.outcome() == AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED)
                && result.receipt().state() == AtomicBenefitReceipt.State.PREPARED;
        if (result.outcome() == AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED
                && result.receipt() != null
                && result.receipt().state() != AtomicBenefitReceipt.State.PREPARED) {
            releaseAtomicBenefitGate(player, true);
            completeTrustedAtomicBenefitReplay(
                    "Kit claim", result.receipt(), completion);
            return;
        }
        if (!prepared) {
            releaseAtomicBenefitGate(player, true);
            if (result.outcome()
                    == AtomicBenefitReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT) {
                failAtomicKitClaim(
                        player,
                        interactive,
                        completion,
                        "operation_id_conflict",
                        "That operation ID belongs to a different trusted request.",
                        null
                );
                return;
            }
            reconcileMembershipState(player);
            String code = result.outcome() == AtomicBenefitReceiptPrepareResult.Outcome.PLAYER_HAS_ACTIVE
                    ? "mutation_in_progress"
                    : "kit_precondition_changed";
            failAtomicKitClaim(player, interactive, completion, code, "Kit eligibility changed before it was reserved.", null);
            return;
        }
        AtomicBenefitReceipt receipt = result.receipt();
        if (!sameConnectedPlayer(player)) {
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), cancellation ->
                    completion.accept(cancellation.success()
                            ? TrustedResult.fail(
                                    "player_disconnected",
                                    "Player disconnected before the Kit grant."
                            )
                            : cancellation));
            return;
        }
        if (!fireKitClaimPreflight(player, guild.id(), kit.id(), source)) {
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), cancellation ->
                    completion.accept(cancellation.success()
                            ? TrustedResult.fail("cancelled", "Kit claim was cancelled.")
                            : cancellation));
            return;
        }
        if (MutationBoundaryHolds.held(
                plugin, MutationBoundary.ATOMIC_BENEFIT_PREPARED, player, receipt.operationId(), receipt.kind())) {
            return;
        }
        CompletableFuture<AtomicBenefitReceipt> applyingFuture = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.markAtomicBenefitReceiptApplying(
                        receipt.operationId(), now())));
        applyingFuture.whenComplete((applying, applyThrowable) -> runMain(() -> {
            if (applyThrowable != null || applying == null
                    || applying.state() != AtomicBenefitReceipt.State.APPLYING) {
                failAtomicBenefitBeforeApply(
                        player,
                        receipt.operationId(),
                        "start atomic Kit grant",
                        applyThrowable,
                        completion
                );
                return;
            }
            applyAtomicKitGrant(player, guild, kit, source, interactive, completion, plan, applying);
        }));
    }

    private void applyAtomicKitGrant(
            Player player,
            GuildDefinition guild,
            KitDefinition kit,
            String source,
            boolean interactive,
            Consumer<TrustedResult<Void>> completion,
            InventoryGrantPlanner.GrantPlan plan,
            AtomicBenefitReceipt receipt
    ) {
        if (!sameConnectedPlayer(player)) {
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), cancellation ->
                    completion.accept(cancellation.success()
                            ? TrustedResult.fail(
                                    "player_disconnected",
                                    "Player disconnected before the Kit grant."
                            )
                            : cancellation));
            return;
        }
        AtomicBenefitPlayerHandoff.InventoryOutcome handoff;
        try {
            handoff = AtomicBenefitPlayerHandoff.applyExactInventory(
                    player.getInventory()::getStorageContents,
                    contents -> {
                        InventoryGrantPlanner.ApplicationResult application =
                                plan.apply(contents);
                        return application.applied()
                                ? Optional.of(application.updatedContents())
                                : Optional.empty();
                    },
                    () -> setAtomicBenefitMarker(player, receipt.playerSequence()),
                    player.getInventory()::setStorageContents
            );
        } catch (RuntimeException ex) {
            quarantineAtomicBenefit(player, "could not durably confirm atomic Kit grant", ex);
            completion.accept(TrustedResult.fail("recovery_required", "Kit recovery requires operator review."));
            return;
        }
        if (handoff == AtomicBenefitPlayerHandoff.InventoryOutcome.DRIFTED) {
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), cancellation -> {
                if (!cancellation.success()) {
                    completion.accept(cancellation);
                    return;
                }
                failAtomicKitClaim(player, interactive, completion, "inventory_drift", "Inventory changed before the Kit grant.", null);
            });
            return;
        }
        CompletableFuture<AtomicBenefitReceipt> appliedFuture = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.markAtomicBenefitReceiptApplied(
                        receipt.operationId(), now())));
        appliedFuture.whenComplete((applied, appliedThrowable) -> runMain(() -> {
            if (appliedThrowable != null || applied == null
                    || (applied.state() != AtomicBenefitReceipt.State.APPLIED
                    && applied.state() != AtomicBenefitReceipt.State.COMMITTED)) {
                quarantineAtomicBenefit(
                        player,
                        "could not durably confirm atomic Kit grant",
                        appliedThrowable
                );
                completion.accept(TrustedResult.fail(
                        "recovery_required", "Kit recovery requires operator review."));
                return;
            }
            persistAtomicBenefitPlayerData(
                    player,
                    applied,
                    "persist atomic Kit grant",
                    () -> sameConnectedPlayer(player),
                    ignored -> {
                        if (MutationBoundaryHolds.held(
                                plugin, MutationBoundary.ATOMIC_BENEFIT_APPLIED, player, receipt.operationId(), receipt.kind())) {
                            return;
                        }
                        commitAtomicKitClaim(
                                player, guild, kit, source, completion, receipt);
                    },
                    saveThrowable -> {
                        quarantineAtomicBenefit(
                                player,
                                "could not persist atomic Kit player data",
                                saveThrowable
                        );
                        completion.accept(TrustedResult.fail(
                                "recovery_required",
                                "Kit recovery requires operator review."
                        ));
                    }
            );
        }));
    }

    private void commitAtomicKitClaim(
            Player player,
            GuildDefinition guild,
            KitDefinition kit,
            String source,
            Consumer<TrustedResult<Void>> completion,
            AtomicBenefitReceipt receipt
    ) {
        CompletableFuture<AtomicBenefitReceiptCommitResult> commitFuture = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.commitAtomicBenefitReceipt(
                        receipt.operationId(), now())));
        commitFuture.whenComplete((commit, throwable) -> runMain(() -> {
            if (throwable != null || commit == null || !commit.committed() || commit.receipt() == null) {
                quarantineAtomicBenefit(player, "could not commit atomic Kit claim", throwable);
                completion.accept(TrustedResult.fail("recovery_required", "Kit recovery requires operator review."));
                return;
            }
            AtomicBenefitOrchestration.TerminalAction terminalAction =
                    AtomicBenefitOrchestration.activeCommitAction(
                            commit.outcome(), commit.receipt().state());
            if (terminalAction == AtomicBenefitOrchestration.TerminalAction.RECOVERY_REQUIRED) {
                quarantineAtomicBenefit(player, "atomic Kit commit returned an invalid terminal state", null);
                completion.accept(TrustedResult.fail(
                        "recovery_required", "Kit recovery requires operator review."));
                return;
            }
            settleCommittedAtomicBenefitInSession(player, commit.receipt());
            kitCooldownCache.computeIfAbsent(player.getUniqueId(), ignored -> new HashMap<>())
                    .put(kit.id(), commit.receipt().committedAt());
            try {
                if (terminalAction == AtomicBenefitOrchestration.TerminalAction.PUBLISH_AND_COMPLETE
                        && sameConnectedPlayer(player)) {
                    playKitClaimEffects(player);
                    Bukkit.getPluginManager().callEvent(new GuildKitClaimCommittedEvent(
                            receipt.operationId(), player, guild.id(), kit.id(), source));
                }
            } catch (RuntimeException ex) {
                logFailure("publish committed atomic Kit claim", ex);
            } finally {
                releaseAtomicBenefitGate(player, true);
                completion.accept(TrustedResult.ok("ok", "Claimed Kit.", null));
            }
        }));
    }

    private boolean fireKitClaimPreflight(
            Player player,
            String guildId,
            String kitId,
            String source
    ) {
        if (plugin == null) {
            return true;
        }
        try {
            GuildKitClaimEvent event = new GuildKitClaimEvent(player, guildId, kitId, source);
            Bukkit.getPluginManager().callEvent(event);
            return !event.isCancelled();
        } catch (RuntimeException ex) {
            logFailure("Kit claim preflight", ex);
            return false;
        }
    }

    private void failAtomicKitClaim(
            Player player,
            boolean interactive,
            Consumer<TrustedResult<Void>> completion,
            String code,
            String message,
            String messageKey
    ) {
        if (interactive && sameConnectedPlayer(player)) {
            if (messageKey == null) {
                player.sendMessage(Component.text(message, NamedTextColor.RED));
            } else {
                messages.send(player, messageKey);
            }
        }
        completion.accept(TrustedResult.fail(code, message));
    }

    private void playKitClaimEffects(Player player) {
        player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.8F, 1.25F);
        player.playSound(player.getLocation(), Sound.UI_TOAST_IN, 0.45F, 1.35F);
        player.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, player.getLocation().add(0D, 1.0D, 0D), 16, 0.45D, 0.35D, 0.45D, 0.02D);
        player.getWorld().spawnParticle(Particle.END_ROD, player.getLocation().add(0D, 1.2D, 0D), 8, 0.25D, 0.3D, 0.25D, 0.01D);
    }

    private List<ItemStack> kitClaimStacks(Player player, GuildDefinition guild, KitDefinition kit, List<ItemStack> kitStacks) {
        if (kitPackageKey == null || kitStacks.isEmpty()) {
            return kitStacks;
        }
        List<ItemStack> packages = new ArrayList<>();
        int totalPackages = Math.max(1, (kitStacks.size() + KIT_PACKAGE_SLOTS - 1) / KIT_PACKAGE_SLOTS);
        for (int packageIndex = 0; packageIndex < totalPackages; packageIndex++) {
            int from = packageIndex * KIT_PACKAGE_SLOTS;
            int to = Math.min(kitStacks.size(), from + KIT_PACKAGE_SLOTS);
            packages.add(kitPackageItem(
                    player,
                    guild.id(),
                    kit.id(),
                    kit.requiredLevel(),
                    kit.name(),
                    kitStacks.subList(from, to),
                    packageIndex + 1,
                    totalPackages
            ));
        }
        return packages;
    }

    private int kitPackageLevel(String guildId, String kitId) {
        if (catalog == null || guildId == null || kitId == null) {
            return 0;
        }
        return catalog.guild(guildId)
                .flatMap(guild -> guild.kit(kitId))
                .map(KitDefinition::requiredLevel)
                .orElse(0);
    }

    private List<ItemStack> compactItemStacks(List<ItemStack> stacks) {
        List<ItemStack> compacted = new ArrayList<>();
        for (ItemStack source : stacks) {
            if (isEmpty(source)) {
                continue;
            }
            ItemStack remaining = source.clone();
            for (ItemStack target : compacted) {
                if (remaining.getAmount() <= 0) {
                    break;
                }
                if (!target.isSimilar(remaining) || target.getAmount() >= target.getMaxStackSize()) {
                    continue;
                }
                int moved = Math.min(remaining.getAmount(), target.getMaxStackSize() - target.getAmount());
                target.setAmount(target.getAmount() + moved);
                remaining.setAmount(remaining.getAmount() - moved);
            }
            while (remaining.getAmount() > 0) {
                int moved = Math.min(remaining.getAmount(), remaining.getMaxStackSize());
                ItemStack stack = remaining.clone();
                stack.setAmount(moved);
                compacted.add(stack);
                remaining.setAmount(remaining.getAmount() - moved);
            }
        }
        return compacted;
    }

    private ItemStack kitPackageItem(
            Player player,
            String guildId,
            String kitId,
            int kitLevel,
            String kitName,
            List<ItemStack> contents,
            int packageNumber,
            int packageTotal
    ) {
        ItemStack packageItem = new ItemStack(kitLevelBundleMaterial(kitLevel), 1);
        ItemMeta meta = packageItem.getItemMeta();
        if (meta == null) {
            return packageItem;
        }

        String displayName = kitPackageInventoryTitle(kitName)
                + (packageTotal > 1 ? " " + packageNumber + "/" + packageTotal : "");
        meta.displayName(Component.text(displayName, NamedTextColor.GOLD)
                .decoration(TextDecoration.ITALIC, false));
        int itemCount = contents.stream()
                .filter(stack -> !isEmpty(stack))
                .mapToInt(ItemStack::getAmount)
                .sum();
        meta.lore(List.of(
                Component.text("Contains " + itemCount + " kit item(s) in " + contents.size() + " stack(s).", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Open to claim items. Nothing can be added.", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Disappears when emptied.", NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.ITALIC, false)
        ));
        if (meta instanceof BundleMeta bundleMeta) {
            bundleMeta.setItems(kitPackagePreviewContents(contents, player.getUniqueId(), UUID.randomUUID().toString()));
        }
        PersistentDataContainer data = meta.getPersistentDataContainer();
        data.set(kitPackageKey, PersistentDataType.BYTE, (byte) 1);
        data.set(kitPackageContentsKey, PersistentDataType.BYTE_ARRAY, serializedItems(contents));
        data.set(kitPackageGuildKey, PersistentDataType.STRING, guildId);
        data.set(kitPackageKitKey, PersistentDataType.STRING, kitId);
        if (kitItemKey != null && kitItemOwnerKey != null && kitItemNameKey != null) {
            data.set(kitItemKey, PersistentDataType.BYTE, (byte) 1);
            data.set(kitItemOwnerKey, PersistentDataType.STRING, player.getUniqueId().toString());
            data.set(kitItemNameKey, PersistentDataType.STRING, displayName);
        }
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        packageItem.setItemMeta(meta);
        return packageItem;
    }

    private List<ItemStack> kitPackagePreviewContents(List<ItemStack> contents, UUID ownerUuid, String packageId) {
        List<ItemStack> preview = contents.stream()
                .filter(stack -> !isEmpty(stack))
                .limit(KIT_PACKAGE_PREVIEW_SLOTS)
                .map(ItemStack::clone)
                .collect(Collectors.toCollection(ArrayList::new));
        fillBundlePreview(preview);
        preview.forEach(stack -> tagKitPackagePreviewItem(stack, ownerUuid, packageId));
        return preview;
    }

    private void tagKitPackagePreviewItem(ItemStack stack, UUID ownerUuid, String packageId) {
        if (kitPackagePreviewItemKey == null || stack == null || stack.getType().isAir()) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        PersistentDataContainer data = meta.getPersistentDataContainer();
        data.remove(kitItemKey);
        data.remove(kitItemOwnerKey);
        data.remove(kitItemNameKey);
        data.set(kitPackagePreviewItemKey, PersistentDataType.BYTE, (byte) 1);
        if (ownerUuid != null && kitPackagePreviewOwnerKey != null) {
            data.set(kitPackagePreviewOwnerKey, PersistentDataType.STRING, ownerUuid.toString());
        }
        if (kitPackagePreviewPackageKey != null) {
            data.set(kitPackagePreviewPackageKey, PersistentDataType.STRING, packageId);
        }
        stack.setItemMeta(meta);
    }

    private void fillBundlePreview(List<ItemStack> preview) {
        int occupancy = bundleOccupancyUnits(preview);
        if (occupancy >= BUNDLE_FULL_UNITS) {
            return;
        }
        for (ItemStack stack : preview) {
            int maxStackSize = Math.max(1, stack.getMaxStackSize());
            if (maxStackSize <= 1 || stack.getAmount() >= maxStackSize) {
                continue;
            }
            int unitsPerItem = Math.max(1, BUNDLE_FULL_UNITS / maxStackSize);
            int neededItems = (BUNDLE_FULL_UNITS - occupancy + unitsPerItem - 1) / unitsPerItem;
            int added = Math.min(neededItems, maxStackSize - stack.getAmount());
            stack.setAmount(stack.getAmount() + added);
            occupancy += added * unitsPerItem;
            if (occupancy >= BUNDLE_FULL_UNITS) {
                return;
            }
        }
    }

    private int bundleOccupancyUnits(List<ItemStack> stacks) {
        int occupancy = 0;
        for (ItemStack stack : stacks) {
            if (isEmpty(stack)) {
                continue;
            }
            int maxStackSize = Math.max(1, stack.getMaxStackSize());
            int unitsPerItem = Math.max(1, BUNDLE_FULL_UNITS / maxStackSize);
            occupancy += stack.getAmount() * unitsPerItem;
        }
        return occupancy;
    }

    private List<ItemStack> kitItemStacks(
            Player player,
            GuildDefinition guild,
            KitDefinition kit,
            KitItemDefinition item,
            Map<String, Set<Material>> randomSelections
    ) {
        if (item.lootTable() == KitItemLootTable.FISHING_TREASURE) {
            List<ItemStack> stacks = new ArrayList<>();
            for (int roll = 0; roll < item.amount(); roll++) {
                stacks.add(fishingTreasureItem(item));
            }
            return stacks;
        }
        if (item.lootTable() == KitItemLootTable.ENCHANTED_BOOK) {
            List<ItemStack> stacks = new ArrayList<>();
            for (int roll = 0; roll < item.amount(); roll++) {
                stacks.add(enchantedBookItem());
            }
            return stacks;
        }
        if (item.lootTable() == KitItemLootTable.BUILDER_RELIC_BLOCK) {
            List<ItemStack> stacks = new ArrayList<>();
            for (int roll = 0; roll < item.amount(); roll++) {
                stacks.add(singleLootTableItem(item));
            }
            return stacks;
        }
        if (item.lootTable() == KitItemLootTable.TRIAL_CHAMBER_REWARD
                || item.lootTable() == KitItemLootTable.OMINOUS_TRIAL_CHAMBER_REWARD) {
            List<ItemStack> stacks = new ArrayList<>();
            for (int roll = 0; roll < item.amount(); roll++) {
                stacks.add(trialChamberRewardItem(item));
            }
            return stacks;
        }
        return kitMaterialItemStacks(player, guild, kit, item, randomSelections);
    }

    private List<ItemStack> kitMaterialItemStacks(
            Player player,
            GuildDefinition guild,
            KitDefinition kit,
            KitItemDefinition item,
            Map<String, Set<Material>> randomSelections
    ) {
        Material material = kitItemMaterial(item, randomSelections);
        int maxStackSize = Math.max(1, material.getMaxStackSize());
        int remaining = item.amount();
        List<ItemStack> stacks = new ArrayList<>();
        while (remaining > 0) {
            int stackAmount = Math.min(remaining, maxStackSize);
            stacks.add(kitMaterialItemStack(player, guild, kit, item, material, stackAmount));
            remaining -= stackAmount;
        }
        return stacks;
    }

    private ItemStack kitMaterialItemStack(
            Player player,
            GuildDefinition guild,
            KitDefinition kit,
            KitItemDefinition item,
            Material material,
            int amount
    ) {
        ItemStack stack = new ItemStack(material, amount);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        String displayName = kitItemName(player, guild, kit, item, material);
        if (!displayName.isBlank()) {
            meta.displayName(Component.text(displayName, NamedTextColor.GOLD)
                    .decoration(TextDecoration.ITALIC, false));
        }
        item.enchantments().forEach((name, level) -> {
            Enchantment enchantment = kitEnchantment(name);
            if (enchantment != null) {
                meta.addEnchant(enchantment, level, true);
            }
        });
        if (item.protectedItem() && kitItemKey != null) {
            PersistentDataContainer data = meta.getPersistentDataContainer();
            data.set(kitItemKey, PersistentDataType.BYTE, (byte) 1);
            data.set(kitItemOwnerKey, PersistentDataType.STRING, player.getUniqueId().toString());
            data.set(kitItemNameKey, PersistentDataType.STRING, displayName);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack fishingTreasureItem(KitItemDefinition item) {
        List<Material> pool = item.lootTable().materials().stream()
                .filter(material -> !item.excludedMaterials().contains(material))
                .toList();
        Material material = pool.get(random.nextInt(pool.size()));
        return switch (material) {
            case BOW, FISHING_ROD -> enchantedDamagedTreasureItem(material);
            case BOOK -> enchantedBookItem();
            default -> new ItemStack(material, 1);
        };
    }

    private ItemStack singleLootTableItem(KitItemDefinition item) {
        List<Material> pool = item.lootTable().materials().stream()
                .filter(material -> !item.excludedMaterials().contains(material))
                .toList();
        Material material = pool.get(random.nextInt(pool.size()));
        return new ItemStack(material, 1);
    }

    private ItemStack trialChamberRewardItem(KitItemDefinition item) {
        List<Material> pool = item.lootTable().materials().stream()
                .filter(material -> !item.excludedMaterials().contains(material))
                .toList();
        Material material = pool.get(random.nextInt(pool.size()));
        boolean ominous = item.lootTable() == KitItemLootTable.OMINOUS_TRIAL_CHAMBER_REWARD;
        return switch (material) {
            case EMERALD -> new ItemStack(material, randomAmount(ominous ? 4 : 2, ominous ? 10 : 4));
            case WIND_CHARGE -> new ItemStack(material, randomAmount(ominous ? 8 : 4, ominous ? 12 : 8));
            case IRON_INGOT -> new ItemStack(material, randomAmount(1, 4));
            case HONEY_BOTTLE -> new ItemStack(material, randomAmount(1, 2));
            case DIAMOND -> new ItemStack(material, randomAmount(ominous ? 2 : 1, ominous ? 3 : 2));
            case GOLDEN_CARROT -> new ItemStack(material, randomAmount(1, 2));
            case BOOK -> enchantedBookItem();
            default -> new ItemStack(material, 1);
        };
    }

    private int randomAmount(int minInclusive, int maxInclusive) {
        return minInclusive + random.nextInt((maxInclusive - minInclusive) + 1);
    }

    private Material kitItemMaterial(KitItemDefinition item, Map<String, Set<Material>> randomSelections) {
        if (item.randomMaterials().isEmpty()) {
            return item.material(random);
        }
        if (!item.randomNoRepeat() || item.randomGroup().isBlank()) {
            return item.material(random);
        }
        Set<Material> selected = randomSelections.computeIfAbsent(item.randomGroup(), ignored -> new HashSet<>());
        Material material = item.material(random, selected);
        selected.add(material);
        return material;
    }

    private ItemStack enchantedBookItem() {
        ItemStack stack = new ItemStack(Material.ENCHANTED_BOOK, 1);
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof EnchantmentStorageMeta storageMeta)) {
            return stack.enchantWithLevels(FISHING_TREASURE_ENCHANT_LEVEL, true, random);
        }
        Enchantment first = randomEnchantedBookEnchant(Set.of());
        if (first == null) {
            return stack;
        }
        storageMeta.addStoredEnchant(first, randomEnchantedBookLevel(first), true);
        if (random.nextInt(100) < 20) {
            Enchantment second = randomEnchantedBookEnchant(storageMeta.getStoredEnchants().keySet());
            if (second != null) {
                storageMeta.addStoredEnchant(second, randomEnchantedBookLevel(second), true);
            }
        }
        stack.setItemMeta(storageMeta);
        return stack;
    }

    private Enchantment randomEnchantedBookEnchant(Set<Enchantment> existing) {
        List<Enchantment> choices = ENCHANTED_BOOK_POOL.stream()
                .map(this::kitEnchantment)
                .filter(java.util.Objects::nonNull)
                .filter(enchantment -> !existing.contains(enchantment))
                .filter(enchantment -> existing.stream().noneMatch(enchantment::conflictsWith))
                .toList();
        if (!choices.isEmpty()) {
            return choices.get(random.nextInt(choices.size()));
        }
        return ENCHANTED_BOOK_POOL.stream()
                .map(this::kitEnchantment)
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    private int randomEnchantedBookLevel(Enchantment enchantment) {
        int minLevel = Math.max(1, enchantment.getStartLevel());
        int maxLevel = Math.max(minLevel, enchantment.getMaxLevel());
        return minLevel + random.nextInt(maxLevel - minLevel + 1);
    }

    private ItemStack enchantedDamagedTreasureItem(Material material) {
        ItemStack stack = new ItemStack(material).enchantWithLevels(FISHING_TREASURE_ENCHANT_LEVEL, true, random);
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof Damageable damageable) {
            int maxDamage = damageable.hasMaxDamage() ? damageable.getMaxDamage() : stack.getType().getMaxDurability();
            if (maxDamage > 0) {
                damageable.setDamage(random.nextInt((maxDamage / 4) + 1));
                stack.setItemMeta(meta);
            }
        }
        return stack;
    }

    private String kitItemName(Player player, GuildDefinition guild, KitDefinition kit, KitItemDefinition item, Material material) {
        String format = item.nameFormat().isBlank()
                ? (item.protectedItem() ? "%player%'s " + prettyMaterial(material) : "")
                : item.nameFormat();
        return format
                .replace("%player%", player.getName())
                .replace("%guild%", guild.name())
                .replace("%kit%", kit.name())
                .replace("%level%", roman(kit.requiredLevel()))
                .replace("%material%", prettyMaterial(material));
    }

    private Enchantment kitEnchantment(String name) {
        Enchantment enchantment = Enchantment.getByName(name);
        if (enchantment != null) {
            return enchantment;
        }
        return Enchantment.getByKey(NamespacedKey.minecraft(name.toLowerCase(Locale.ROOT)));
    }

    private void openShopInventory(Player player, GuildDefinition guild, ShopStock stock, boolean member, int requestedPage) {
        ShopPricing pricing = shopPricing().orElse(null);
        if (pricing == null) {
            sendShopClosed(player);
            return;
        }
        List<ShopDisplayEntry> entries = shopDisplayEntries(pricing, guild, stock, member);
        if (entries.isEmpty()) {
            player.sendMessage(Component.text("This guild shop is empty right now.", NamedTextColor.YELLOW));
            return;
        }
        int totalPages = Math.max(1, (int) Math.ceil(entries.size() / (double) SHOP_PAGE_SIZE));
        int page = Math.max(0, Math.min(requestedPage, totalPages - 1));
        GuildShopHolder holder = new GuildShopHolder(guild.id(), page);
        Inventory inventory = Bukkit.createInventory(holder, SHOP_INVENTORY_SLOTS, guild.name() + " Guild Shop " + (page + 1) + "/" + totalPages);
        holder.setInventory(inventory);

        int start = page * SHOP_PAGE_SIZE;
        int end = Math.min(entries.size(), start + SHOP_PAGE_SIZE);
        for (int index = start; index < end; index++) {
            ShopDisplayEntry entry = entries.get(index);
            int slot = index - start;
            inventory.setItem(slot, entry.display());
            holder.setStockKey(slot, entry.stockKey());
        }

        inventory.setItem(SHOP_PAGE_SLOT, pageInfoItem(page, totalPages, entries.size()));
        if (page > 0) {
            inventory.setItem(SHOP_PREVIOUS_SLOT, navigationItem(Material.ARROW, "Previous Page", "Page " + page));
            holder.setAction(SHOP_PREVIOUS_SLOT, GuildShopHolder.Action.PREVIOUS_PAGE);
        }
        if (page + 1 < totalPages) {
            inventory.setItem(SHOP_NEXT_SLOT, navigationItem(Material.ARROW, "Next Page", "Page " + (page + 2)));
            holder.setAction(SHOP_NEXT_SLOT, GuildShopHolder.Action.NEXT_PAGE);
        }
        player.openInventory(inventory);
    }

    private List<ShopDisplayEntry> shopDisplayEntries(ShopPricing pricing, GuildDefinition guild, ShopStock stock, boolean member) {
        ArrayList<ShopDisplayEntry> entries = new ArrayList<>();
        Set<Material> sellableMaterials = GuildStockRules.stockableMaterials(guild, catalog.shopCurrency());
        for (Map.Entry<Material, Integer> entry : stock.materials().entrySet()) {
            Material material = entry.getKey();
            if (!sellableMaterials.contains(material)) {
                continue;
            }
            ShopOffer offer = shopOffer(pricing, guild, material, entry.getValue(), member);
            if (offer != null) {
                entries.add(materialShopEntry(material, entry.getValue(), offer, member));
            }
        }
        for (PotionStockEntry entry : stock.potions()) {
            ShopOffer offer = shopOffer(pricing, guild, entry.material(), entry.potionType(), prettyPotion(entry), entry.amount(), member);
            if (offer != null) {
                entries.add(potionShopEntry(entry, offer, member));
            }
        }
        return entries;
    }

    private ShopDisplayEntry materialShopEntry(Material material, int amount, ShopOffer offer, boolean member) {
        ItemStack display = new ItemStack(material, displayAmount(material, offer.quantity()));
        ItemMeta meta = display.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(prettyMaterial(material), NamedTextColor.GOLD));
            meta.lore(List.of(
                    Component.text("Stock: " + amount, NamedTextColor.GRAY),
                    Component.text((member ? "Member" : "Visitor") + " price: " + offer.description(), NamedTextColor.GREEN),
                    Component.text("Click to buy " + offer.quantity() + ".", NamedTextColor.YELLOW)
            ));
            hideGuiItemDetails(meta);
            display.setItemMeta(meta);
        }
        return new ShopDisplayEntry(materialStockKey(material), display);
    }

    private ShopDisplayEntry potionShopEntry(PotionStockEntry entry, ShopOffer offer, boolean member) {
        ItemStack display = potionItem(entry.material(), entry.potionType(), displayAmount(entry.material(), offer.quantity()));
        ItemMeta meta = display.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(prettyPotion(entry), NamedTextColor.GOLD));
            meta.lore(List.of(
                    Component.text("Stock: " + entry.amount(), NamedTextColor.GRAY),
                    Component.text((member ? "Member" : "Visitor") + " price: " + offer.description(), NamedTextColor.GREEN),
                    Component.text("Click to buy " + offer.quantity() + ".", NamedTextColor.YELLOW)
            ));
            display.setItemMeta(meta);
        }
        return new ShopDisplayEntry(potionStockKey(entry.material(), entry.potionType()), display);
    }

    private ItemStack pageInfoItem(int page, int totalPages, int entries) {
        ItemStack item = new ItemStack(Material.BOOK);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text("Page " + (page + 1) + " of " + totalPages, NamedTextColor.GOLD));
            meta.lore(List.of(Component.text(entries + " stocked item types", NamedTextColor.GRAY)));
            hideGuiItemDetails(meta);
            item.setItemMeta(meta);
        }
        return item;
    }

    private ItemStack navigationItem(Material material, String name, String lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(name, NamedTextColor.YELLOW));
            meta.lore(List.of(Component.text(lore, NamedTextColor.GRAY)));
            hideGuiItemDetails(meta);
            item.setItemMeta(meta);
        }
        return item;
    }

    private void buyShopItem(ShopPricing pricing, Player player, GuildDefinition guild, Material material, int available, boolean member, int page) {
        ShopOffer offer = shopOffer(pricing, guild, material, available, member);
        if (offer == null) {
            releaseAtomicBenefitGate(player, true);
            player.sendMessage(Component.text("That item is out of stock.", NamedTextColor.RED));
            return;
        }
        beginAtomicShopPurchase(
                player,
                guild,
                material,
                null,
                available,
                offer,
                materialStacks(material, offer.quantity()),
                page
        );
    }

    private void buyPotionShopItem(ShopPricing pricing, Player player, GuildDefinition guild, ShopSelectionStock stock, boolean member, int page) {
        ShopOffer offer = shopOffer(pricing, guild, stock.material(), stock.potionType(), prettyPotion(stock.material(), stock.potionType()), stock.amount(), member);
        if (offer == null) {
            releaseAtomicBenefitGate(player, true);
            player.sendMessage(Component.text("That item is out of stock.", NamedTextColor.RED));
            return;
        }
        beginAtomicShopPurchase(
                player,
                guild,
                stock.material(),
                stock.potionType(),
                stock.amount(),
                offer,
                potionStacks(stock.material(), stock.potionType(), offer.quantity()),
                page
        );
    }

    private void beginAtomicShopPurchase(
            Player player,
            GuildDefinition guild,
            Material material,
            PotionType potionType,
            int expectedStock,
            ShopOffer offer,
            List<ItemStack> rewards,
            int page
    ) {
        InventoryExchangePlanner.ExchangePlan plan;
        CompletableFuture<AtomicBenefitReceiptPrepareResult> future;
        AtomicBenefitOrchestration.PrepareIntent prepareIntent;
        try {
            Material currency = catalog.shopCurrency();
            if (countEligibleShopCurrency(player, currency) < offer.price()) {
                releaseAtomicBenefitGate(player, true);
                player.sendMessage(Component.text(
                        "You need " + offer.price() + " " + prettyMaterial(currency) + " to buy that.",
                        NamedTextColor.RED
                ));
                return;
            }
            plan = InventoryExchangePlanner.plan(
                    player.getInventory().getStorageContents(),
                    currency,
                    offer.price(),
                    rewards,
                    this::isEligibleShopCurrency
            ).orElse(null);
            if (plan == null) {
                releaseAtomicBenefitGate(player, true);
                messages.send(player, "inventory-full");
                return;
            }
            byte[] payload = AtomicMutationPayloadCodec.encodeItemStacks(plan.rewards());
            UUID operationId = UUID.randomUUID();
            Instant preparedAt = now();
            prepareIntent = new AtomicBenefitOrchestration.PrepareIntent(
                    operationId,
                    potionType == null
                            ? AtomicBenefitReceipt.Kind.SHOP_MATERIAL_PURCHASE
                            : AtomicBenefitReceipt.Kind.SHOP_POTION_PURCHASE,
                    player.getUniqueId(),
                    guild.id(),
                    material.name(),
                    potionType == null ? null : potionType.name(),
                    payload,
                    0,
                    0L,
                    null,
                    0,
                    offer.quantity(),
                    offer.price(),
                    currency.name(),
                    preparedAt
            );
            future = supplyStorage(repo ->
                    retryStorageBoundary(() -> potionType == null
                            ? repo.prepareShopMaterialPurchaseReceipt(
                                    operationId,
                                    player.getUniqueId(),
                                    guild.id(),
                                    material,
                                    expectedStock,
                                    offer.quantity(),
                                    currency,
                                    offer.price(),
                                    payload,
                                    preparedAt
                            )
                            : repo.prepareShopPotionPurchaseReceipt(
                                    operationId,
                                    player.getUniqueId(),
                                    guild.id(),
                                    material,
                                    potionType,
                                    expectedStock,
                                    offer.quantity(),
                                    currency,
                                    offer.price(),
                                    payload,
                                    preparedAt
                            )));
        } catch (RuntimeException ex) {
            releaseAtomicBenefitGate(player, true);
            logFailure("plan atomic Shop purchase", ex);
            if (sameConnectedPlayer(player)) {
                player.sendMessage(Component.text(
                        "Could not plan that Shop purchase. Please try again.",
                        NamedTextColor.RED
                ));
            }
            return;
        }
        future.whenComplete((result, throwable) -> runMain(() -> handleAtomicShopPrepared(
                player,
                page,
                plan,
                prepareIntent,
                result,
                throwable
        )));
    }

    private void handleAtomicShopPrepared(
            Player player,
            int page,
            InventoryExchangePlanner.ExchangePlan plan,
            AtomicBenefitOrchestration.PrepareIntent prepareIntent,
            AtomicBenefitReceiptPrepareResult result,
            Throwable throwable
    ) {
        if (throwable != null || result == null) {
            reconcileAtomicBenefitPrepareAcknowledgement(
                    player,
                    prepareIntent,
                    "prepare atomic Shop purchase",
                    throwable,
                    recovered -> handleAtomicShopPrepared(
                            player,
                            page,
                            plan,
                            prepareIntent,
                            new AtomicBenefitReceiptPrepareResult(
                                    AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED,
                                    recovered
                            ),
                            null
                    ),
                    replay -> finishAtomicShopPrepareReplay(player, page, replay),
                    () -> failAtomicShopPrepare(player),
                    () -> failAtomicShopPrepare(player),
                    () -> {
                    }
            );
            return;
        }
        boolean prepared = result.receipt() != null
                && (result.outcome() == AtomicBenefitReceiptPrepareResult.Outcome.PREPARED
                || result.outcome() == AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED)
                && result.receipt().state() == AtomicBenefitReceipt.State.PREPARED;
        if (!prepared) {
            releaseAtomicBenefitGate(player, true);
            if (sameConnectedPlayer(player)) {
                player.sendMessage(Component.text(
                        result.outcome() == AtomicBenefitReceiptPrepareResult.Outcome.OUT_OF_STOCK
                                ? "That item is out of stock."
                                : "Another guild action is still being confirmed.",
                        NamedTextColor.RED
                ));
            }
            return;
        }
        AtomicBenefitReceipt receipt = result.receipt();
        if (!sameConnectedPlayer(player)) {
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), null);
            return;
        }
        if (MutationBoundaryHolds.held(
                plugin, MutationBoundary.ATOMIC_BENEFIT_PREPARED, player, receipt.operationId(), receipt.kind())) {
            return;
        }
        CompletableFuture<AtomicBenefitReceipt> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.markAtomicBenefitReceiptApplying(
                        receipt.operationId(), now())));
        future.whenComplete((applying, applyThrowable) -> runMain(() -> {
            if (applyThrowable != null || applying == null
                    || applying.state() != AtomicBenefitReceipt.State.APPLYING) {
                failAtomicBenefitBeforeApply(
                        player,
                        receipt.operationId(),
                        "start atomic Shop exchange",
                        applyThrowable,
                        ignored -> {
                        }
                );
                return;
            }
            applyAtomicShopPurchase(
                    player,
                    page,
                    plan,
                    applying
            );
        }));
    }

    private void failAtomicShopPrepare(Player player) {
        if (sameConnectedPlayer(player)) {
            player.sendMessage(Component.text(
                    "Could not reserve that Shop purchase. Please try again.",
                    NamedTextColor.RED
            ));
        }
    }

    private void finishAtomicShopPrepareReplay(
            Player player,
            int page,
            AtomicBenefitReceipt receipt
    ) {
        if (!sameConnectedPlayer(player)) {
            return;
        }
        player.sendMessage(Component.text(
                receipt.state() == AtomicBenefitReceipt.State.CANCELLED
                        ? "That Shop purchase was cancelled."
                        : "That Shop purchase was already confirmed.",
                receipt.state() == AtomicBenefitReceipt.State.CANCELLED
                        ? NamedTextColor.YELLOW
                        : NamedTextColor.GREEN
        ));
        openShopPage(player, receipt.guildId(), page);
    }

    private void applyAtomicShopPurchase(
            Player player,
            int page,
            InventoryExchangePlanner.ExchangePlan plan,
            AtomicBenefitReceipt receipt
    ) {
        if (!sameConnectedPlayer(player)) {
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), null);
            return;
        }
        AtomicBenefitPlayerHandoff.InventoryOutcome handoff;
        try {
            handoff = AtomicBenefitPlayerHandoff.applyExactInventory(
                    player.getInventory()::getStorageContents,
                    contents -> {
                        InventoryExchangePlanner.ApplicationResult application =
                                plan.apply(contents);
                        return application.applied()
                                ? Optional.of(application.updatedContents())
                                : Optional.empty();
                    },
                    () -> setAtomicBenefitMarker(player, receipt.playerSequence()),
                    player.getInventory()::setStorageContents
            );
        } catch (RuntimeException ex) {
            quarantineAtomicBenefit(player, "could not durably confirm atomic Shop exchange", ex);
            return;
        }
        if (handoff == AtomicBenefitPlayerHandoff.InventoryOutcome.DRIFTED) {
            cancelAtomicBenefitBeforeApply(player, receipt.operationId(), cancellation -> {
                if (!cancellation.success()) {
                    return;
                }
                if (sameConnectedPlayer(player)) {
                    player.sendMessage(Component.text(
                            "Your inventory changed before the Shop exchange. Nothing was charged.",
                            NamedTextColor.YELLOW
                    ));
                }
            });
            return;
        }
        CompletableFuture<AtomicBenefitReceipt> appliedFuture = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.markAtomicBenefitReceiptApplied(
                        receipt.operationId(), now())));
        appliedFuture.whenComplete((applied, appliedThrowable) -> runMain(() -> {
            if (appliedThrowable != null || applied == null
                    || (applied.state() != AtomicBenefitReceipt.State.APPLIED
                    && applied.state() != AtomicBenefitReceipt.State.COMMITTED)) {
                quarantineAtomicBenefit(
                        player,
                        "could not durably confirm atomic Shop exchange",
                        appliedThrowable
                );
                return;
            }
            persistAtomicBenefitPlayerData(
                    player,
                    applied,
                    "persist atomic Shop exchange",
                    () -> sameConnectedPlayer(player),
                    ignored -> {
                        if (MutationBoundaryHolds.held(
                                plugin, MutationBoundary.ATOMIC_BENEFIT_APPLIED, player, receipt.operationId(), receipt.kind())) {
                            return;
                        }
                        commitAtomicShopPurchase(player, page, receipt);
                    },
                    saveThrowable -> quarantineAtomicBenefit(
                            player,
                            "could not persist atomic Shop player data",
                            saveThrowable
                    )
            );
        }));
    }

    private void commitAtomicShopPurchase(
            Player player,
            int page,
            AtomicBenefitReceipt receipt
    ) {
        CompletableFuture<AtomicBenefitReceiptCommitResult> future = supplyStorage(repo ->
                retryStorageBoundary(() -> repo.commitAtomicBenefitReceipt(
                        receipt.operationId(), now())));
        future.whenComplete((commit, throwable) -> runMain(() -> {
            if (throwable != null || commit == null || !commit.committed()
                    || commit.receipt() == null || !commit.receipt().shopOperation()) {
                quarantineAtomicBenefit(player, "could not commit atomic Shop purchase", throwable);
                return;
            }
            AtomicBenefitReceipt committedReceipt = commit.receipt();
            AtomicBenefitOrchestration.TerminalAction terminalAction =
                    AtomicBenefitOrchestration.activeCommitAction(
                            commit.outcome(), committedReceipt.state());
            if (terminalAction == AtomicBenefitOrchestration.TerminalAction.RECOVERY_REQUIRED) {
                quarantineAtomicBenefit(player, "atomic Shop commit returned an invalid terminal state", null);
                return;
            }
            settleCommittedAtomicBenefitInSession(player, committedReceipt);
            reportShopSale(committedReceipt);
            try {
                if (terminalAction == AtomicBenefitOrchestration.TerminalAction.PUBLISH_AND_COMPLETE
                        && sameConnectedPlayer(player)) {
                    Material committedMaterial = Material.valueOf(committedReceipt.subject());
                    PotionType committedPotionType = switch (committedReceipt.kind()) {
                        case SHOP_MATERIAL_PURCHASE -> null;
                        case SHOP_POTION_PURCHASE -> PotionType.valueOf(
                                Objects.requireNonNull(
                                        committedReceipt.variant(),
                                        "committed Shop potion variant"
                                )
                        );
                        default -> throw new IllegalStateException(
                                "Committed receipt is not a Shop purchase"
                        );
                    };
                    Material committedCurrency = Material.valueOf(
                            Objects.requireNonNull(
                                    committedReceipt.shopCurrency(),
                                    "committed Shop currency"
                            )
                    );
                    Bukkit.getPluginManager().callEvent(new GuildShopPurchaseCommittedEvent(
                            committedReceipt.operationId(),
                            player,
                            committedReceipt.guildId(),
                            committedMaterial,
                            committedPotionType,
                            committedReceipt.shopQuantity(),
                            committedCurrency,
                            committedReceipt.shopPrice(),
                            pluginSource()
                    ));
                    String itemName = committedPotionType == null
                            ? prettyMaterial(committedMaterial)
                            : prettyPotion(committedMaterial, committedPotionType);
                    player.sendMessage(Component.text(
                            "Bought " + committedReceipt.shopQuantity() + " " + itemName + " for "
                                    + committedReceipt.shopPrice() + " "
                                    + prettyMaterial(committedCurrency) + ".",
                            NamedTextColor.GREEN
                    ));
                }
            } catch (RuntimeException ex) {
                logFailure("publish committed atomic Shop purchase", ex);
            } finally {
                releaseAtomicBenefitGate(player, true);
            }
            try {
                if (sameConnectedPlayer(player)) {
                    openShopPage(player, committedReceipt.guildId(), page);
                }
            } catch (RuntimeException ex) {
                logFailure("reopen Shop after committed purchase", ex);
            }
        }));
    }

    private ShopOffer shopOffer(ShopPricing pricing, GuildDefinition guild, Material material, int available, boolean member) {
        return shopOffer(pricing, guild, material, null, prettyMaterial(material), available, member);
    }

    private ShopOffer shopOffer(ShopPricing pricing, GuildDefinition guild, Material material, PotionType potionType, String itemName, int available, boolean member) {
        int stackSize = bundleSize(material);
        ShopPricing.Offer offer = pricing.offer(pricing.goodsValue(guild, material, potionType, stackSize), stackSize, available, member)
                .orElse(null);
        if (offer == null) {
            return null;
        }
        String currencyName = prettyMaterial(pricing.currency());
        if (offer.price() == 1) {
            return new ShopOffer(offer.quantity(), 1,
                    formatQuantity(offer.quantity(), material, itemName) + " for 1 " + currencyName);
        }
        return new ShopOffer(offer.quantity(), offer.price(),
                "1 " + itemName + " for " + offer.price() + " " + currencyName + "s");
    }

    private int bundleSize(Material material) {
        return Math.max(1, material.getMaxStackSize());
    }

    private int displayAmount(Material material, int quantity) {
        return Math.max(1, Math.min(quantity, bundleSize(material)));
    }

    private String formatQuantity(int quantity, Material material) {
        return formatQuantity(quantity, material, prettyMaterial(material));
    }

    private String formatQuantity(int quantity, Material material, String itemName) {
        int bundleSize = bundleSize(material);
        if (bundleSize > 1 && quantity >= bundleSize && quantity % bundleSize == 0) {
            int stacks = quantity / bundleSize;
            return stacks + " stack" + (stacks == 1 ? "" : "s");
        }
        return quantity + " " + itemName;
    }

    private void giveItems(Player player, Material material, int amount) {
        int remaining = amount;
        int maxStackSize = bundleSize(material);
        while (remaining > 0) {
            int stackAmount = Math.min(maxStackSize, remaining);
            player.getInventory().addItem(new ItemStack(material, stackAmount));
            remaining -= stackAmount;
        }
    }

    private boolean hasItems(Player player, List<ItemAmount> items) {
        return items.stream().allMatch(item -> countItems(player, Set.of(item.material())) >= item.amount());
    }

    private boolean hasSpaceForItemStacks(Player player, List<ItemStack> items) {
        List<ItemStack> simulated = new ArrayList<>();
        for (ItemStack content : player.getInventory().getStorageContents()) {
            simulated.add(content == null ? null : content.clone());
        }
        for (ItemStack item : items) {
            if (!placeInSimulatedInventory(simulated, item)) {
                return false;
            }
        }
        return true;
    }

    private int countItems(Player player, Set<Material> acceptedMaterials) {
        int count = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (item != null && !item.getType().isAir() && acceptedMaterials.contains(item.getType())) {
                count += item.getAmount();
            }
        }
        return count;
    }

    private List<ItemAmount> removeItems(Player player, List<ItemAmount> items) {
        List<ItemAmount> removed = new ArrayList<>();
        for (ItemAmount item : items) {
            removed.addAll(removeItems(player, Set.of(item.material()), item.amount()));
        }
        return List.copyOf(removed);
    }

    private List<ItemAmount> removeItems(Player player, Set<Material> acceptedMaterials, int amount) {
        Map<Material, Integer> removed = new HashMap<>();
        int remaining = amount;
        ItemStack[] contents = player.getInventory().getStorageContents();
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack item = contents[i];
            if (item == null || item.getType().isAir() || !acceptedMaterials.contains(item.getType())) {
                continue;
            }
            int take = Math.min(remaining, item.getAmount());
            Material material = item.getType();
            if (take >= item.getAmount()) {
                contents[i] = null;
            } else {
                item.setAmount(item.getAmount() - take);
            }
            removed.merge(material, take, Integer::sum);
            remaining -= take;
        }
        if (!removed.isEmpty()) {
            player.getInventory().setStorageContents(contents);
        }
        return itemAmounts(removed);
    }

    private boolean hasSpaceForItems(Player player, List<ItemAmount> items) {
        List<ItemStack> simulated = new ArrayList<>();
        for (ItemStack content : player.getInventory().getStorageContents()) {
            simulated.add(content == null ? null : content.clone());
        }
        for (ItemAmount item : items) {
            if (!placeInSimulatedInventory(simulated, item.material(), item.amount())) {
                return false;
            }
        }
        return true;
    }

    private List<ItemAmount> itemAmounts(Map<Material, Integer> amounts) {
        return amounts.entrySet().stream()
                .filter(entry -> entry.getValue() > 0)
                .map(entry -> new ItemAmount(entry.getKey(), entry.getValue()))
                .toList();
    }

    private List<ItemAmount> stockableItems(List<ItemAmount> items) {
        Material currency = catalog.shopCurrency();
        Material currencyBlock = shopCurrencyBlock(currency);
        return items.stream()
                .filter(item -> item.material() != currency)
                .filter(item -> item.material() != currencyBlock)
                .filter(item -> !isPotionMaterial(item.material()))
                .toList();
    }

    private List<AssignmentItemAmount> assignmentStockCredit(List<AssignmentItemAmount> debit) {
        Material currency = catalog.shopCurrency();
        Material currencyBlock = shopCurrencyBlock(currency);
        return debit.stream()
                .filter(item -> item.material() != currency)
                .filter(item -> item.material() != currencyBlock)
                .filter(item -> !isPotionMaterial(item.material()) || item.potionType() != null)
                .toList();
    }

    private Material shopCurrencyBlock(Material currency) {
        String currencyName = currency.name();
        String blockStem = currencyName.endsWith("_INGOT")
                ? currencyName.substring(0, currencyName.length() - "_INGOT".length())
                : currencyName;
        return Material.matchMaterial(blockStem + "_BLOCK");
    }

    private String materialStockKey(Material material) {
        return "material:" + material.name();
    }

    private String potionStockKey(Material material, PotionType potionType) {
        return "potion:" + material.name() + ":" + potionType.name();
    }

    private ShopStockKey shopStockKey(String stockKey) {
        if (stockKey == null || stockKey.isBlank()) {
            return null;
        }
        String[] parts = stockKey.split(":");
        if (parts.length == 2 && parts[0].equals("material")) {
            Material material = Material.matchMaterial(parts[1]);
            return material == null ? null : new ShopStockKey(material, null);
        }
        if (parts.length == 3 && parts[0].equals("potion")) {
            Material material = Material.matchMaterial(parts[1]);
            if (!isPotionMaterial(material)) {
                return null;
            }
            try {
                return new ShopStockKey(material, PotionType.valueOf(parts[2]));
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
        return null;
    }

    private ShopSelectionStock shopSelectionStock(GuildRepository repo, String guildId, ShopStockKey key) {
        if (key.potionType() == null) {
            return new ShopSelectionStock(key.material(), null, repo.guildStock(guildId).getOrDefault(key.material(), 0));
        }
        int amount = repo.guildPotionStock(guildId).stream()
                .filter(entry -> entry.material() == key.material() && entry.potionType() == key.potionType())
                .mapToInt(PotionStockEntry::amount)
                .findFirst()
                .orElse(0);
        return new ShopSelectionStock(key.material(), key.potionType(), amount);
    }

    private List<ItemStack> potionStacks(Material material, PotionType potionType, int amount) {
        List<ItemStack> stacks = new ArrayList<>();
        int remaining = amount;
        while (remaining > 0) {
            int stackAmount = Math.min(Math.max(1, material.getMaxStackSize()), remaining);
            stacks.add(potionItem(material, potionType, stackAmount));
            remaining -= stackAmount;
        }
        return stacks;
    }

    private List<ItemStack> materialStacks(Material material, int amount) {
        List<ItemStack> stacks = new ArrayList<>();
        int remaining = amount;
        while (remaining > 0) {
            int stackAmount = Math.min(Math.max(1, material.getMaxStackSize()), remaining);
            stacks.add(new ItemStack(material, stackAmount));
            remaining -= stackAmount;
        }
        return List.copyOf(stacks);
    }

    private int countEligibleShopCurrency(Player player, Material currency) {
        int count = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (!isEmpty(stack)
                    && stack.getType() == currency
                    && isEligibleShopCurrency(stack)) {
                count = Math.addExact(count, stack.getAmount());
            }
        }
        return count;
    }

    private boolean isEligibleShopCurrency(ItemStack stack) {
        return stack != null
                && !stack.getType().isAir()
                && !isProtectedKitItem(stack)
                && !isKitPackage(stack)
                && !isKitPackagePreviewItem(stack);
    }

    private ItemStack potionItem(Material material, PotionType potionType, int amount) {
        ItemStack stack = new ItemStack(material, amount);
        stack.editMeta(PotionMeta.class, meta -> meta.setBasePotionType(potionType));
        return stack;
    }

    private String prettyPotion(PotionStockEntry entry) {
        return prettyPotion(entry.material(), entry.potionType());
    }

    private String prettyPotion(Material material, PotionType potionType) {
        String type = potionType.name().toLowerCase(Locale.ROOT).replace('_', ' ');
        return switch (material) {
            case SPLASH_POTION -> "Splash Potion of " + type;
            case LINGERING_POTION -> "Lingering Potion of " + type;
            default -> "Potion of " + type;
        };
    }

    private int totalAmount(List<ItemAmount> items) {
        return items.stream().mapToInt(ItemAmount::amount).sum();
    }

    private String requirementSummary(List<JoinRequirement> requirements) {
        if (requirements.isEmpty()) {
            return "nothing";
        }
        return requirements.stream()
                .map(requirement -> formatAmount(requirement.amount()) + " " + requirement.label())
                .collect(Collectors.joining(", "));
    }

    private void sendMissingJoinRequirements(Player player, List<JoinRequirement> requirements, String action) {
        Component message = Component.text(
                "You need " + requirementSummary(requirements) + " to " + action + ".",
                NamedTextColor.RED
        );
        String examples = requirementExamples(requirements);
        if (!examples.isBlank()) {
            message = message.append(Component.text(" Example stock items: " + examples + ".", NamedTextColor.YELLOW));
        }
        player.sendMessage(message);
    }

    private String requirementExamples(List<JoinRequirement> requirements) {
        List<Material> materials = requirements.stream()
                .flatMap(requirement -> requirement.materials().stream())
                .distinct()
                .collect(Collectors.toCollection(ArrayList::new));
        Collections.shuffle(materials, random);
        return materials.stream()
                .limit(5)
                .map(this::prettyMaterial)
                .collect(Collectors.joining(", "));
    }

    private String formatAmount(int amount) {
        if (amount >= 64 && amount % 64 == 0) {
            int stacks = amount / 64;
            return stacks + " stack" + (stacks == 1 ? "" : "s");
        }
        return String.valueOf(amount);
    }

    private String prettyMaterial(Material material) {
        return material.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private List<String> kitLore(KitDefinition kit, String status) {
        List<String> lore = new ArrayList<>();
        lore.add(status);
        lore.add("Kit id: " + kit.id());
        if (kit.items().isEmpty()) {
            lore.add("No items configured.");
            return lore;
        }
        lore.add("Contains:");
        int shown = 0;
        for (KitItemDefinition item : kit.items()) {
            if (shown >= 8) {
                lore.add("+" + (kit.items().size() - shown) + " more item(s)");
                break;
            }
            lore.add("- " + kitItemSummary(item));
            shown++;
        }
        return lore;
    }

    private String kitItemSummary(KitItemDefinition item) {
        List<String> details = new ArrayList<>();
        if (item.protectedItem()) {
            details.add("player-bound");
        }
        item.enchantments().forEach((name, level) -> details.add(prettyKey(name) + " " + level));
        String suffix = details.isEmpty() ? "" : " (" + String.join(", ", details) + ")";
        if (!item.randomMaterials().isEmpty()) {
            String options = item.randomMaterials().stream()
                    .map(this::prettyMaterial)
                    .collect(Collectors.joining(", "));
            return item.amount() + " random item from: " + options + suffix;
        }
        if (item.lootTable() != null) {
            String summary = item.amount() + " " + item.lootTable().displayName() + " roll(s)";
            if (!item.excludedMaterials().isEmpty()) {
                String excluded = item.excludedMaterials().stream()
                        .map(this::prettyMaterial)
                        .collect(Collectors.joining(", "));
                summary += ", excluding: " + excluded;
            }
            return summary + suffix;
        }
        return formatQuantity(item.amount(), item.material()) + suffix;
    }

    private static String passivePerkPreferenceKey(String guildId, String perkKey) {
        return normalizePreferenceKey(guildId) + ":" + normalizePreferenceKey(perkKey);
    }

    private static String normalizePreferenceKey(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replace('-', '_');
    }

    private void hideGuiItemDetails(ItemMeta meta) {
        meta.addItemFlags(
                ItemFlag.HIDE_ATTRIBUTES,
                ItemFlag.HIDE_ADDITIONAL_TOOLTIP,
                ItemFlag.HIDE_UNBREAKABLE,
                ItemFlag.HIDE_DESTROYS,
                ItemFlag.HIDE_PLACED_ON,
                ItemFlag.HIDE_DYE,
                ItemFlag.HIDE_ARMOR_TRIM,
                ItemFlag.HIDE_STORED_ENCHANTS
        );
    }

    private record ShopOffer(int quantity, int price, String description) {
    }

    public void recordProgress(Player player, TaskType type, Material material, EntityType entityType, int amount) {
        recordProgress(player, type, material, entityType, null, Set.of(), null, amount);
    }

    public void recordProgress(Player player, TaskType type, Material material, EntityType entityType, PotionType potionType, int amount) {
        recordProgress(player, type, material, entityType, null, Set.of(), potionType, amount);
    }

    public void recordProgress(
            Player player,
            TaskType type,
            Material material,
            EntityType entityType,
            String biome,
            Set<String> enchantments,
            int amount
    ) {
        recordProgress(player, type, material, entityType, biome, enchantments, null, amount);
    }

    public void recordProgress(
            Player player,
            TaskType type,
            Material material,
            EntityType entityType,
            String biome,
            Set<String> enchantments,
            PotionType potionType,
            int amount
    ) {
        beginAssignmentProgressMutation(
                player,
                new AssignmentProgressBuffer.Progress(
                        type,
                        material,
                        entityType,
                        biome,
                        enchantments,
                        potionType,
                        amount
                ),
                null
        );
    }

    public void adminSetProgress(Player player, int xp) {
        adminSetProgress(player, xp, ignored -> {
        });
    }

    public void adminSetProgress(
            Player player,
            int xp,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        beginPlayerProgressMutation(
                player.getUniqueId(),
                player.getName(),
                ignored -> Math.max(0, xp),
                false,
                false,
                afterChanged
        );
    }

    /**
     * What {@link #adminSetProgress} would store for a player whose data is loaded, or why it would
     * refuse, by the same rules. It only looks. Server thread.
     *
     * @param playerUuid the player; {@code not_loaded} when their data is not in memory
     * @param xp the Guild XP to set
     */
    public TrustedResult<GuildXpChange> previewAdminProgress(UUID playerUuid, int xp) {
        TrustedResult<GuildDefinition> possible = previewMemberChange(playerUuid);
        return possible.success()
                ? guildXpChange(stateCache.get(playerUuid), ignored -> Math.max(0, xp))
                : TrustedResult.fail(possible.code(), possible.message());
    }

    /**
     * Whether an administrator's change to this player's Guild XP or Assignment set can start now, or
     * why {@link #adminSetProgress}, {@link #adminResetProgress}, {@link #rerollAssignments} and
     * {@link #clearAssignments} would refuse it. A reroll also needs something to draw, which
     * {@link #previewReroll} says. It only looks. Server thread.
     *
     * @param playerUuid the player; {@code not_loaded} when not all of their data is in memory
     * @return the player's guild, or the refusal
     */
    public TrustedResult<GuildDefinition> previewMemberChange(UUID playerUuid) {
        TrustedResult<GuildDefinition> refusal = playerMutationRefusal(playerUuid);
        if (refusal != null) {
            return refusal;
        }
        return playerDataLoaded(playerUuid)
                ? configuredGuild(stateCache.get(playerUuid))
                : TrustedResult.fail("not_loaded", "The player's guild data is not loaded.");
    }

    /**
     * The Assignments that {@link #rerollAssignments} would draw from for a player whose data is
     * loaded, or why it would refuse, by the same rules. It only looks. Server thread.
     *
     * @param playerUuid the player; {@code not_loaded} when not all of their data is in memory
     * @return at least one Assignment, or the refusal
     */
    public TrustedResult<List<TaskDefinition>> previewReroll(UUID playerUuid) {
        TrustedResult<GuildDefinition> possible = previewMemberChange(playerUuid);
        return possible.success()
                ? drawableAssignments(possible.value(), stateCache.get(playerUuid))
                : TrustedResult.fail(possible.code(), possible.message());
    }

    public void adminAddProgress(Player player, int xp) {
        adminAddProgress(player, xp, ignored -> {
        });
    }

    public void adminAddProgress(
            Player player,
            int xp,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        beginPlayerProgressMutation(
                player.getUniqueId(),
                player.getName(),
                state -> clampGuildXp((long) state.xp() + xp),
                false,
                false,
                afterChanged
        );
    }

    public void adminResetProgress(Player player) {
        adminResetProgress(player, ignored -> {
        });
    }

    public void adminResetProgress(
            Player player,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        beginPlayerProgressMutation(
                player.getUniqueId(),
                player.getName(),
                ignored -> 0,
                true,
                false,
                afterChanged
        );
    }

    public void rerollAssignments(Player player) {
        rerollAssignments(player, ignored -> {
        });
    }

    public void rerollAssignments(
            Player player,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterRerolled
    ) {
        trustedRerollAssignments(player.getUniqueId(), result -> {
            if (result.success() && sameConnectedPlayer(player)) {
                sendAssignmentNotice(player, "assignment-issued", result.value());
            }
            afterRerolled.accept(result);
        });
    }

    public void clearAssignments(Player player) {
        clearAssignments(player, ignored -> {
        });
    }

    public void clearAssignments(
            Player player,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterCleared
    ) {
        trustedClearAssignments(player.getUniqueId(), afterCleared);
    }

    private void beginAssignmentProgressMutation(
            Player player,
            AssignmentProgressBuffer.Progress progress,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterRecorded
    ) {
        beginAssignmentProgressMutation(
                UUID.randomUUID(),
                null,
                player,
                progress,
                null,
                afterRecorded
        );
    }

    private void beginAssignmentProgressMutation(
            Player player,
            AssignmentProgressBuffer.Progress progress,
            AssignmentProgressMutationPreflight preflight,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterRecorded
    ) {
        beginAssignmentProgressMutation(
                UUID.randomUUID(),
                null,
                player,
                progress,
                preflight,
                afterRecorded
        );
    }

    private void beginAssignmentProgressMutation(
            UUID operationId,
            String callerFingerprint,
            Player player,
            AssignmentProgressBuffer.Progress progress,
            AssignmentProgressMutationPreflight preflight,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterRecorded
    ) {
        UUID playerUuid = player.getUniqueId();
        if (progress.type() == null || progress.amount() <= 0) {
            if (afterRecorded != null) {
                afterRecorded.accept(TrustedResult.fail(
                        "invalid_progress", "Assignment progress requires a type and positive amount."));
            }
            return;
        }
        boolean internalGameplayProgress = callerFingerprint == null
                && preflight == null
                && afterRecorded == null;
        if (!tryBeginBufferedPlayerMutation(playerUuid)) {
            if (internalGameplayProgress) {
                if (!assignmentProgressBuffer.bufferIfActive(playerUuid, progress)) {
                    assignmentProgressBuffer.buffer(playerUuid, progress);
                    membershipMutationGate.runAfterIdle(
                            playerUuid,
                            () -> scheduleBufferedAssignmentProgressReplay(playerUuid),
                            failure -> logFailure(
                                    "schedule Assignment progress after player mutation",
                                    failure
                            )
                    );
                }
            } else if (afterRecorded != null) {
                afterRecorded.accept(TrustedResult.fail(
                        "mutation_in_progress", "Another guild change is already in progress."));
            }
            return;
        }

        PlayerGuildState state = stateCache.get(playerUuid);
        List<ActiveAssignment> assignments = assignmentCache.get(playerUuid);
        if (state == null || assignments == null) {
            if (internalGameplayProgress) {
                assignmentProgressBuffer.bufferIfActive(playerUuid, progress);
            }
            releaseBufferedPlayerMutation(
                    playerUuid,
                    player,
                    AtomicBenefitOrchestration.ReplayMode.NONE
            );
            warmPlayer(player);
            if (afterRecorded != null) {
                afterRecorded.accept(TrustedResult.fail(
                        "state_not_loaded", "Guild state is still loading."));
            }
            return;
        }
        if (!state.hasGuild()) {
            releaseBufferedPlayerMutation(playerUuid, player, true);
            if (afterRecorded != null) {
                afterRecorded.accept(TrustedResult.fail("no_guild", "Player is not in a guild."));
            }
            return;
        }

        if (preflight != null) {
            boolean allowed;
            try {
                allowed = preflight.allow(state, List.copyOf(assignments));
            } catch (RuntimeException ex) {
                releaseBufferedPlayerMutation(playerUuid, player, true);
                logFailure("run Assignment progress mutation preflight", ex);
                if (afterRecorded != null) {
                    afterRecorded.accept(TrustedResult.fail(
                            "event_error", "An Assignment event listener failed."));
                }
                return;
            }
            if (!allowed) {
                releaseBufferedPlayerMutation(playerUuid, player, true);
                if (afterRecorded != null) {
                    afterRecorded.accept(TrustedResult.fail(
                            "cancelled", "Operation was cancelled by an event listener."));
                }
                return;
            }
        }

        Instant occurredAt = now();
        List<AssignmentProgressMutation.Update> updates = new ArrayList<>();
        Map<Long, ActiveAssignment> changedAssignments = new LinkedHashMap<>();
        for (ActiveAssignment assignment : assignments) {
            if (assignment.turnedIn()
                    || assignment.expired(occurredAt)
                    || assignment.complete()
                    || assignment.type() != progress.type()) {
                continue;
            }
            if (progress.material() != null && !assignment.matches(progress.material())) {
                continue;
            }
            if (progress.entityType() != null && !assignment.matches(progress.entityType())) {
                continue;
            }
            if (progress.biome() != null && !assignment.matchesBiome(progress.biome())) {
                continue;
            }
            if (!progress.enchantments().isEmpty()
                    && !assignment.matchesAnyEnchantments(progress.enchantments())) {
                continue;
            }
            if (!assignment.potions().isEmpty()
                    && !assignment.matchesPotion(progress.potionType())) {
                continue;
            }
            int nextProgress = (int) Math.min(
                    assignment.goal(),
                    (long) assignment.progress() + progress.amount()
            );
            if (nextProgress <= assignment.progress()) {
                continue;
            }
            updates.add(new AssignmentProgressMutation.Update(assignment, nextProgress));
            changedAssignments.put(assignment.id(), assignment);
        }

        if (updates.isEmpty()) {
            List<ActiveAssignment> unchangedAssignments = List.copyOf(assignments);
            if (callerFingerprint == null) {
                releaseBufferedPlayerMutation(playerUuid, player, true);
                if (afterRecorded != null) {
                    afterRecorded.accept(TrustedResult.ok(
                            "ok",
                            "No matching Assignment progress needed updating.",
                            unchangedAssignments
                    ));
                }
                return;
            }
            submitAssignmentProgressCallerNoop(
                    operationId,
                    callerFingerprint,
                    playerUuid,
                    state.guildId(),
                    occurredAt,
                    unchangedAssignments,
                    result -> {
                        if (result != null && result.committed()) {
                            List<ActiveAssignment> committed = List.copyOf(result.assignments());
                            assignmentCache.put(playerUuid, committed);
                            releaseBufferedPlayerMutation(playerUuid, player, true);
                            if (afterRecorded != null) {
                                afterRecorded.accept(TrustedResult.ok(
                                        "ok",
                                        "No matching Assignment progress needed updating.",
                                        committed
                                ));
                            }
                            return;
                        }
                        releaseBufferedPlayerMutation(
                                playerUuid,
                                player,
                                AtomicBenefitOrchestration.ReplayMode.NONE
                        );
                        invalidatePlayerMutationSnapshot(playerUuid);
                        if (afterRecorded != null) {
                            String code = result != null
                                    && result.outcome()
                                    == AssignmentProgressMutationResult.Outcome.OPERATION_ID_CONFLICT
                                    ? "operation_id_conflict"
                                    : "progress_conflict";
                            afterRecorded.accept(TrustedResult.fail(
                                    code,
                                    "Assignment state changed before the no-op could be recorded."
                            ));
                        }
                    },
                    throwable -> {
                        releaseBufferedPlayerMutation(
                                playerUuid,
                                player,
                                AtomicBenefitOrchestration.ReplayMode.NONE
                        );
                        invalidatePlayerMutationSnapshot(playerUuid);
                        logFailure("record Assignment-progress no-op", throwable);
                        if (afterRecorded != null) {
                            afterRecorded.accept(TrustedResult.fail(
                                    "storage_error",
                                    "Could not save Assignment progress."
                            ));
                        }
                    }
            );
            return;
        }

        AssignmentProgressMutation mutation = new AssignmentProgressMutation(
                operationId,
                playerUuid,
                state.guildId(),
                occurredAt,
                updates
        );
        submitAssignmentProgressMutation(
                mutation,
                callerFingerprint,
                result -> {
                    if (result != null && result.committed()) {
                        List<ActiveAssignment> committed = List.copyOf(result.assignments());
                        try {
                            assignmentCache.put(playerUuid, committed);
                            if (sameConnectedPlayer(player)) {
                                for (AssignmentProgressMutation.Update update : mutation.updates()) {
                                    ActiveAssignment assignment = changedAssignments.get(
                                            update.assignmentId());
                                    if (assignment != null
                                            && update.newProgress() >= assignment.goal()) {
                                        player.sendActionBar(Component.text(
                                                "Guild assignment complete: "
                                                        + assignment.description(),
                                                NamedTextColor.GREEN
                                        ));
                                    }
                                }
                                refreshTaskScoreboard(player, false);
                            }
                        } catch (RuntimeException ex) {
                            logFailure("publish committed Assignment progress", ex);
                        } finally {
                            releaseBufferedPlayerMutation(playerUuid, player, true);
                            if (afterRecorded != null) {
                                afterRecorded.accept(TrustedResult.ok(
                                        "ok", "Recorded assignment progress.", committed));
                            }
                        }
                        return;
                    }

                    if (internalGameplayProgress) {
                        assignmentProgressBuffer.bufferIfActive(playerUuid, progress);
                    }
                    releaseBufferedPlayerMutation(
                            playerUuid,
                            player,
                            AtomicBenefitOrchestration.ReplayMode.NONE
                    );
                    invalidatePlayerMutationSnapshot(playerUuid);
                    if (afterRecorded != null) {
                        String code = result != null
                                && result.outcome()
                                == AssignmentProgressMutationResult.Outcome.OPERATION_ID_CONFLICT
                                ? "operation_id_conflict"
                                : "progress_conflict";
                        afterRecorded.accept(TrustedResult.fail(
                                code,
                                "Assignment state changed before progress could be committed."));
                    }
                },
                throwable -> {
                    if (internalGameplayProgress) {
                        pendingAssignmentProgressRecoveries.putIfAbsent(
                                playerUuid,
                                new PendingAssignmentProgressRecovery(mutation, progress)
                        );
                    }
                    releaseBufferedPlayerMutation(
                            playerUuid,
                            player,
                            AtomicBenefitOrchestration.ReplayMode.NONE
                    );
                    invalidatePlayerMutationSnapshot(playerUuid);
                    logFailure("record Assignment progress", throwable);
                    if (afterRecorded != null) {
                        afterRecorded.accept(TrustedResult.fail(
                                "storage_error", "Could not save Assignment progress."));
                    }
                }
        );
    }

    private void submitAssignmentProgressMutation(
            AssignmentProgressMutation mutation,
            Consumer<AssignmentProgressMutationResult> success,
            Consumer<Throwable> failure
    ) {
        submitAssignmentProgressMutation(mutation, null, success, failure);
    }

    private void submitAssignmentProgressMutation(
            AssignmentProgressMutation mutation,
            String callerFingerprint,
            Consumer<AssignmentProgressMutationResult> success,
            Consumer<Throwable> failure
    ) {
        submitAssignmentProgressMutationAttempt(
                supplyStorage(repo -> callerFingerprint == null
                        ? repo.mutateAssignmentProgress(mutation)
                        : repo.mutateAssignmentProgressForCaller(mutation, callerFingerprint)),
                mutation,
                callerFingerprint,
                true,
                success,
                failure
        );
    }

    private void submitAssignmentProgressMutationAttempt(
            CompletableFuture<AssignmentProgressMutationResult> future,
            AssignmentProgressMutation mutation,
            String callerFingerprint,
            boolean retry,
            Consumer<AssignmentProgressMutationResult> success,
            Consumer<Throwable> failure
    ) {
        future.whenComplete((result, throwable) -> {
            if (throwable != null && retry) {
                submitAssignmentProgressMutationAttempt(
                        supplyStorage(repo -> callerFingerprint == null
                                ? repo.mutateAssignmentProgress(mutation)
                                : repo.mutateAssignmentProgressForCaller(
                                        mutation, callerFingerprint)),
                        mutation,
                        callerFingerprint,
                        false,
                        success,
                        failure
                );
                return;
            }
            runMain(() -> {
                if (throwable != null) {
                    failure.accept(throwable);
                } else {
                    success.accept(result);
                }
            });
        });
    }

    private void submitAssignmentProgressCallerNoop(
            UUID operationId,
            String callerFingerprint,
            UUID playerUuid,
            String expectedGuildId,
            Instant occurredAt,
            List<ActiveAssignment> expectedAssignments,
            Consumer<AssignmentProgressMutationResult> success,
            Consumer<Throwable> failure
    ) {
        submitAssignmentProgressCallerNoopAttempt(
                operationId,
                callerFingerprint,
                playerUuid,
                expectedGuildId,
                occurredAt,
                expectedAssignments,
                true,
                success,
                failure
        );
    }

    private void submitAssignmentProgressCallerNoopAttempt(
            UUID operationId,
            String callerFingerprint,
            UUID playerUuid,
            String expectedGuildId,
            Instant occurredAt,
            List<ActiveAssignment> expectedAssignments,
            boolean retry,
            Consumer<AssignmentProgressMutationResult> success,
            Consumer<Throwable> failure
    ) {
        supplyStorage(repo -> repo.recordAssignmentProgressCallerNoop(
                operationId,
                callerFingerprint,
                playerUuid,
                expectedGuildId,
                occurredAt,
                expectedAssignments
        )).whenComplete((result, throwable) -> {
            if (throwable != null && retry) {
                submitAssignmentProgressCallerNoopAttempt(
                        operationId,
                        callerFingerprint,
                        playerUuid,
                        expectedGuildId,
                        occurredAt,
                        expectedAssignments,
                        false,
                        success,
                        failure
                );
                return;
            }
            runMain(() -> {
                if (throwable != null) {
                    failure.accept(throwable);
                } else {
                    success.accept(result);
                }
            });
        });
    }

    private void beginPlayerProgressMutation(
            UUID playerUuid,
            String playerName,
            Function<PlayerGuildState, Integer> targetXp,
            boolean resetRelatedState,
            boolean announceLevelUp,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        beginPlayerProgressMutation(
                UUID.randomUUID(),
                null,
                playerUuid,
                playerName,
                targetXp,
                resetRelatedState,
                announceLevelUp,
                null,
                afterChanged
        );
    }

    private void beginPlayerProgressMutation(
            UUID playerUuid,
            String playerName,
            Function<PlayerGuildState, Integer> targetXp,
            boolean resetRelatedState,
            boolean announceLevelUp,
            GuildXpMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        beginPlayerProgressMutation(
                UUID.randomUUID(),
                null,
                playerUuid,
                playerName,
                targetXp,
                resetRelatedState,
                announceLevelUp,
                preflight,
                afterChanged
        );
    }

    private void beginPlayerProgressMutation(
            UUID operationId,
            String callerFingerprint,
            UUID playerUuid,
            String playerName,
            Function<PlayerGuildState, Integer> targetXp,
            boolean resetRelatedState,
            boolean announceLevelUp,
            GuildXpMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        TrustedResult<PlayerGuildState> refusal = playerMutationRefusal(playerUuid);
        if (refusal != null || !tryBeginBufferedPlayerMutation(playerUuid)) {
            afterChanged.accept(refusal != null ? refusal : playerMutationInProgress());
            return;
        }
        trustedMember(playerUuid, loaded -> {
            if (!loaded.success()) {
                releaseBufferedPlayerMutation(playerUuid, null, true);
                afterChanged.accept(TrustedResult.fail(loaded.code(), loaded.message()));
                return;
            }

            PlayerGuildState state = loaded.value();
            TrustedResult<GuildXpChange> change = guildXpChange(state, targetXp);
            if (!change.success()) {
                releaseBufferedPlayerMutation(playerUuid, null, true);
                afterChanged.accept(TrustedResult.fail(change.code(), change.message()));
                return;
            }
            int newXp = change.value().newXp();
            int newLevel = change.value().newLevel();
            if (preflight != null) {
                boolean allowed;
                try {
                    allowed = preflight.allow(state, newXp, newLevel);
                } catch (RuntimeException ex) {
                    releaseBufferedPlayerMutation(playerUuid, null, true);
                    logFailure("run Guild XP mutation preflight", ex);
                    afterChanged.accept(TrustedResult.fail(
                            "event_error", "A Guild XP event listener failed."));
                    return;
                }
                if (!allowed) {
                    releaseBufferedPlayerMutation(playerUuid, null, true);
                    afterChanged.accept(TrustedResult.fail(
                            "cancelled", "Operation was cancelled by an event listener."));
                    return;
                }
            }
            Instant occurredAt = now();
            String effectiveName = playerName == null || playerName.isBlank()
                    ? state.playerName()
                    : playerName.trim();
            PlayerStateMutation mutation = resetRelatedState
                    ? PlayerStateMutation.resetProgress(
                            operationId,
                            playerUuid,
                            effectiveName,
                            state.guildId(),
                            state.xp(),
                            state.level(),
                            occurredAt
                    )
                    : PlayerStateMutation.setProgress(
                            operationId,
                            playerUuid,
                            effectiveName,
                            state.guildId(),
                            state.xp(),
                            state.level(),
                            newXp,
                            newLevel,
                            occurredAt
                    );
            submitPlayerStateMutation(
                    mutation,
                    callerFingerprint,
                    result -> handlePlayerProgressMutationResult(
                            mutation,
                            state,
                            result,
                            announceLevelUp,
                            afterChanged
                    ),
                    throwable -> {
                        releaseBufferedPlayerMutation(
                                playerUuid,
                                null,
                                AtomicBenefitOrchestration.ReplayMode.NONE
                        );
                        invalidatePlayerMutationSnapshot(playerUuid);
                        logFailure("mutate player Guild progress", throwable);
                        afterChanged.accept(TrustedResult.fail(
                                "storage_error", "Could not save Guild XP."));
                    }
            );
        });
    }

    private void handlePlayerProgressMutationResult(
            PlayerStateMutation mutation,
            PlayerGuildState previousState,
            PlayerStateMutationResult result,
            boolean announceLevelUp,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        UUID playerUuid = mutation.playerUuid();
        if (result == null || !result.committed() || result.playerState() == null) {
            String code = result != null
                    && result.outcome() == PlayerStateMutationResult.Outcome.OPERATION_ID_CONFLICT
                    ? "operation_id_conflict"
                    : "mutation_conflict";
            releaseBufferedPlayerMutation(
                    playerUuid,
                    null,
                    AtomicBenefitOrchestration.ReplayMode.NONE
            );
            invalidatePlayerMutationSnapshot(playerUuid);
            afterChanged.accept(TrustedResult.fail(
                    code, "Guild state changed before that progress update committed."));
            return;
        }

        try {
            cacheCommittedPlayerStateMutation(mutation, previousState, result, announceLevelUp);
        } catch (RuntimeException ex) {
            logFailure("publish committed Guild progress", ex);
        } finally {
            releaseBufferedPlayerMutation(playerUuid, null, true);
            afterChanged.accept(TrustedResult.ok(
                    "ok", "Updated Guild XP.", result.playerState()));
        }
    }

    private void submitPlayerStateMutation(
            PlayerStateMutation mutation,
            Consumer<PlayerStateMutationResult> success,
            Consumer<Throwable> failure
    ) {
        submitPlayerStateMutation(mutation, null, success, failure);
    }

    private void submitPlayerStateMutation(
            PlayerStateMutation mutation,
            String callerFingerprint,
            Consumer<PlayerStateMutationResult> success,
            Consumer<Throwable> failure
    ) {
        submitPlayerStateMutationAttempt(
                supplyStorage(repo -> callerFingerprint == null
                        ? repo.mutatePlayerState(mutation)
                        : repo.mutatePlayerStateForCaller(mutation, callerFingerprint)),
                mutation,
                callerFingerprint,
                true,
                success,
                failure
        );
    }

    private void submitPlayerStateMutationAttempt(
            CompletableFuture<PlayerStateMutationResult> future,
            PlayerStateMutation mutation,
            String callerFingerprint,
            boolean retry,
            Consumer<PlayerStateMutationResult> success,
            Consumer<Throwable> failure
    ) {
        future.whenComplete((result, throwable) -> {
            if (throwable != null && retry) {
                submitPlayerStateMutationAttempt(
                        supplyStorage(repo -> callerFingerprint == null
                                ? repo.mutatePlayerState(mutation)
                                : repo.mutatePlayerStateForCaller(
                                        mutation, callerFingerprint)),
                        mutation,
                        callerFingerprint,
                        false,
                        success,
                        failure
                );
                return;
            }
            runMain(() -> {
                if (throwable != null) {
                    failure.accept(throwable);
                } else {
                    success.accept(result);
                }
            });
        });
    }

    private void cacheCommittedPlayerStateMutation(
            PlayerStateMutation mutation,
            PlayerGuildState previousState,
            PlayerStateMutationResult result,
            boolean announceLevelUp
    ) {
        PlayerGuildState committed = result.playerState();
        UUID playerUuid = committed.playerUuid();
        stateCache.put(playerUuid, committed);
        assignmentCache.put(playerUuid, List.copyOf(result.assignments()));
        if (mutation.action() == PlayerStateMutation.Action.RESET_PROGRESS) {
            kitCooldownCache.put(playerUuid, new HashMap<>());
            assignmentStreakCache.put(
                    playerUuid,
                    AssignmentStreak.empty(playerUuid, committed.guildId(), committed.updatedAt())
            );
        }
        Player online = plugin == null ? null : Bukkit.getPlayer(playerUuid);
        if (online != null && online.isOnline()) {
            updateGuildIdentityDisplay(online);
            if (announceLevelUp && committed.level() > previousState.level()) {
                GuildDefinition guild = guild(committed.guildId());
                if (guild != null) {
                    announceGuildLevelUp(online, guild, committed.level());
                }
            }
            refreshTaskScoreboard(online, false);
        }
    }

    private boolean tryBeginBufferedPlayerMutation(UUID playerUuid) {
        if (!membershipMutationGate.tryBegin(playerUuid)) {
            return false;
        }
        try {
            assignmentProgressBuffer.begin(playerUuid);
            return true;
        } catch (RuntimeException ex) {
            assignmentProgressBuffer.end(playerUuid);
            membershipMutationGate.end(playerUuid);
            logFailure("start player mutation progress buffering", ex);
            return false;
        }
    }

    private void releaseBufferedPlayerMutation(UUID playerUuid, Player expectedPlayer, boolean replayProgress) {
        releaseBufferedPlayerMutation(
                playerUuid,
                expectedPlayer,
                replayProgress
                        ? AtomicBenefitOrchestration.ReplayMode.CURRENT_SESSION
                        : AtomicBenefitOrchestration.ReplayMode.NONE
        );
    }

    private void releaseBufferedPlayerMutation(
            UUID playerUuid,
            Player expectedPlayer,
            AtomicBenefitOrchestration.ReplayMode replayMode
    ) {
        try {
            AtomicBenefitOrchestration.releaseAndReplay(
                    // After shutdown this can run on the storage thread, and replay is server-thread
                    // work. Buffered progress is in-memory and ends with the plugin either way.
                    mainThread.isClosed() ? AtomicBenefitOrchestration.ReplayMode.NONE : replayMode,
                    () -> assignmentProgressBuffer.end(playerUuid),
                    () -> membershipMutationGate.end(playerUuid),
                    expectedPlayer,
                    () -> plugin == null ? null : Bukkit.getPlayer(playerUuid),
                    this::sameConnectedPlayer,
                    this::replayBufferedAssignmentProgress
            );
        } catch (RuntimeException ex) {
            logFailure("replay Assignment progress after player mutation", ex);
        }
    }

    /**
     * Drops every field from a conflicted player-mutation snapshot before
     * authoritative hydration. Buffered progress remains queued and is replayed
     * only after that hydration publishes a coherent player snapshot.
     */
    private void invalidatePlayerMutationSnapshot(UUID playerUuid) {
        try {
            clearPlayerCaches(playerUuid);
            if (!asyncMode() || hydrationGate.isActive(playerUuid)) {
                return;
            }
            Player currentPlayer = Bukkit.getPlayer(playerUuid);
            if (currentPlayer != null && sameConnectedPlayer(currentPlayer)) {
                warmPlayer(currentPlayer);
            }
        } catch (RuntimeException ex) {
            logFailure("reload conflicted player-mutation snapshot", ex);
        }
    }

    /**
     * Why no change of a player's stored progress or Assignment set can start now, or null when one
     * can. It only looks. {@link #tryBeginBufferedPlayerMutation} then takes the player.
     */
    private <T> TrustedResult<T> playerMutationRefusal(UUID playerUuid) {
        if (provisionalKitPackageUnpackOperations.containsKey(playerUuid)) {
            return TrustedResult.fail(
                    "reconnect_required",
                    "Reconnect before another guild mutation so the Kit-package receipt can settle."
            );
        }
        if (playerMutationRecoveryBlocked(playerUuid)) {
            return TrustedResult.fail("recovery_required", "Player guild state is awaiting recovery.");
        }
        return membershipMutationGate.isActive(playerUuid) ? playerMutationInProgress() : null;
    }

    private static <T> TrustedResult<T> playerMutationInProgress() {
        return TrustedResult.fail("mutation_in_progress", "Another guild change is already in progress.");
    }

    /** The guild that a player's stored progress and Assignments belong to, or why they cannot be changed. */
    private TrustedResult<GuildDefinition> configuredGuild(PlayerGuildState state) {
        if (!state.hasGuild()) {
            return TrustedResult.fail("no_guild", "Player is not in a guild.");
        }
        GuildDefinition guild = guild(state.guildId());
        return guild == null
                ? TrustedResult.fail("unknown_guild", "Stored guild is not in the current catalog.")
                : TrustedResult.ok("ok", "Found the player's guild.", guild);
    }

    /**
     * The Assignments that a member's set is drawn from, or why no new set can replace the old one.
     * The Guild Shop's stock never empties a draw, so the Guild Level is the only reason.
     */
    private static TrustedResult<List<TaskDefinition>> drawableAssignments(GuildDefinition guild, PlayerGuildState member) {
        return NoOpenAssignment.at(guild, member.level())
                .map(nothing -> TrustedResult.<List<TaskDefinition>>fail(NoOpenAssignment.CODE,
                        nothing.so("the plugin cannot draw a set and changed nothing")))
                .orElseGet(() -> TrustedResult.ok("ok", "Found the open Assignments.",
                        AssignmentSelector.openAt(guild.tasks(), member.level())));
    }

    /** What a change of Guild XP stores for this player, or why there is nothing to change. */
    private TrustedResult<GuildXpChange> guildXpChange(PlayerGuildState state, Function<PlayerGuildState, Integer> targetXp) {
        TrustedResult<GuildDefinition> membership = configuredGuild(state);
        if (!membership.success()) {
            return TrustedResult.fail(membership.code(), membership.message());
        }
        GuildDefinition guild = membership.value();
        int newXp;
        try {
            newXp = clampGuildXp(targetXp.apply(state));
        } catch (RuntimeException ex) {
            return TrustedResult.fail("invalid_progress", "Could not calculate the requested Guild XP.");
        }
        return TrustedResult.ok("ok", "Calculated the Guild XP change.",
                new GuildXpChange(state, guild, newXp, Leveling.levelForXp(guild.levelThresholds(), newXp)));
    }

    private boolean playerMutationRecoveryBlocked(UUID playerUuid) {
        return pausedRecovery(playerUuid) != null
                || provisionalKitPackageUnpackOperations.containsKey(playerUuid)
                || pendingAssignmentProgressRecoveries.containsKey(playerUuid)
                || hydrationGate.isActive(playerUuid);
    }

    private int clampGuildXp(long xp) {
        return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, xp));
    }

    private void beginAssignmentSetMutation(
            UUID playerUuid,
            AssignmentSetChange change,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterChanged
    ) {
        beginAssignmentSetMutation(
                UUID.randomUUID(), null, playerUuid, change, afterChanged);
    }

    private void beginAssignmentSetMutation(
            UUID operationId,
            String callerFingerprint,
            UUID playerUuid,
            AssignmentSetChange change,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterChanged
    ) {
        if (playerUuid == null) {
            afterChanged.accept(TrustedResult.fail("invalid_player", "Player UUID cannot be null."));
            return;
        }
        TrustedResult<List<ActiveAssignment>> refusal = playerMutationRefusal(playerUuid);
        if (refusal != null || !tryBeginBufferedPlayerMutation(playerUuid)) {
            afterChanged.accept(refusal != null ? refusal : playerMutationInProgress());
            return;
        }
        trustedMember(playerUuid, loaded -> {
            if (!loaded.success()) {
                releaseBufferedPlayerMutation(playerUuid, null, true);
                afterChanged.accept(TrustedResult.fail(loaded.code(), loaded.message()));
                return;
            }

            PlayerGuildState state = loaded.value();
            TrustedResult<GuildDefinition> membership = configuredGuild(state);
            if (!membership.success()) {
                releaseBufferedPlayerMutation(playerUuid, null, true);
                afterChanged.accept(TrustedResult.fail(membership.code(), membership.message()));
                return;
            }
            GuildDefinition guild = membership.value();

            Instant occurredAt = now();
            if (change == AssignmentSetChange.CLEAR) {
                PlayerStateMutation mutation = PlayerStateMutation.clearAssignments(
                        operationId,
                        playerUuid,
                        state.playerName(),
                        state.guildId(),
                        state.xp(),
                        state.level(),
                        occurredAt
                );
                submitPlayerStateMutation(
                        mutation,
                        callerFingerprint,
                        result -> handleAssignmentSetMutationResult(
                                mutation, state, result, false, afterChanged),
                        throwable -> failAssignmentSetMutation(
                                playerUuid, "clear Assignments", throwable, afterChanged)
                );
                return;
            }

            TrustedResult<List<TaskDefinition>> drawable = drawableAssignments(guild, state);
            if (!drawable.success()) {
                releaseBufferedPlayerMutation(playerUuid, null, true);
                afterChanged.accept(TrustedResult.fail(drawable.code(), drawable.message()));
                return;
            }

            Instant expiresAt = occurredAt.plus(catalog.assignmentDuration());
            AtomicReference<PlayerStateMutation> prepared = new AtomicReference<>();
            CompletableFuture<PlayerStateMutationResult> future = supplyStorage(repo -> {
                List<TaskDefinition> selected = AssignmentSelector.selectStockAware(
                        guild.tasks(),
                        catalog.assignmentCount(),
                        state.level(),
                        random,
                        repo.guildStock(guild.id()),
                        repo.guildPotionStock(guild.id())
                );
                PlayerStateMutation mutation = PlayerStateMutation.replaceAssignments(
                        operationId,
                        playerUuid,
                        state.playerName(),
                        state.guildId(),
                        state.xp(),
                        state.level(),
                        selected,
                        occurredAt,
                        expiresAt,
                        occurredAt
                );
                prepared.set(mutation);
                return callerFingerprint == null
                        ? repo.mutatePlayerState(mutation)
                        : repo.mutatePlayerStateForCaller(mutation, callerFingerprint);
            });
            future.whenComplete((result, throwable) -> {
                PlayerStateMutation mutation = prepared.get();
                if (throwable != null && mutation != null) {
                    submitPlayerStateMutation(
                            mutation,
                            callerFingerprint,
                            retryResult -> handleAssignmentSetMutationResult(
                                    mutation, state, retryResult, true, afterChanged),
                            retryThrowable -> failAssignmentSetMutation(
                                    playerUuid,
                                    "replace Assignments",
                                    retryThrowable,
                                    afterChanged
                            )
                    );
                    return;
                }
                runMain(() -> {
                    if (throwable != null || mutation == null) {
                        failAssignmentSetMutation(
                                playerUuid,
                                "prepare replacement Assignments",
                                throwable == null
                                        ? new IllegalStateException("Assignment mutation was not prepared")
                                        : throwable,
                                afterChanged
                        );
                    } else {
                        handleAssignmentSetMutationResult(
                                mutation, state, result, true, afterChanged);
                    }
                });
            });
        });
    }

    private void handleAssignmentSetMutationResult(
            PlayerStateMutation mutation,
            PlayerGuildState previousState,
            PlayerStateMutationResult result,
            boolean replaced,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterChanged
    ) {
        UUID playerUuid = mutation.playerUuid();
        if (result == null || !result.committed() || result.playerState() == null) {
            String code = result != null
                    && result.outcome() == PlayerStateMutationResult.Outcome.OPERATION_ID_CONFLICT
                    ? "operation_id_conflict"
                    : "mutation_conflict";
            releaseBufferedPlayerMutation(
                    playerUuid,
                    null,
                    AtomicBenefitOrchestration.ReplayMode.NONE
            );
            invalidatePlayerMutationSnapshot(playerUuid);
            afterChanged.accept(TrustedResult.fail(
                    code, "Guild state changed before the Assignment update committed."));
            return;
        }

        List<ActiveAssignment> committed = List.copyOf(result.assignments());
        try {
            cacheCommittedPlayerStateMutation(mutation, previousState, result, false);
        } catch (RuntimeException ex) {
            logFailure("publish committed Assignment update", ex);
        } finally {
            releaseBufferedPlayerMutation(playerUuid, null, true);
            afterChanged.accept(TrustedResult.ok(
                    "ok",
                    replaced ? "Rerolled guild assignments." : "Cleared guild assignments.",
                    committed
            ));
        }
    }

    private void failAssignmentSetMutation(
            UUID playerUuid,
            String operation,
            Throwable throwable,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterChanged
    ) {
        releaseBufferedPlayerMutation(
                playerUuid,
                null,
                AtomicBenefitOrchestration.ReplayMode.NONE
        );
        invalidatePlayerMutationSnapshot(playerUuid);
        logFailure(operation, throwable);
        afterChanged.accept(TrustedResult.fail(
                "storage_error", "Could not save the Assignment update."));
    }

    private <T, R> void resolveCallerOperation(
            CompletableFuture<CallerOperationLookup<T>> future,
            String operation,
            Function<T, TrustedResult<R>> replayedResult,
            Runnable startNew,
            Consumer<TrustedResult<R>> completion
    ) {
        future.whenComplete((lookup, throwable) -> runMain(() -> {
            if (throwable != null || lookup == null) {
                if (throwable != null) {
                    logFailure(operation, throwable);
                }
                completion.accept(TrustedResult.fail(
                        "storage_error", "Could not verify the trusted operation ID."));
                return;
            }
            switch (lookup.outcome()) {
                case NOT_FOUND -> startNew.run();
                case REPLAYED -> completion.accept(replayedResult.apply(lookup.result()));
                case OPERATION_ID_CONFLICT -> completion.accept(TrustedResult.fail(
                        "operation_id_conflict",
                        "That operation ID belongs to a different trusted request."
                ));
            }
        }));
    }

    private TrustedResult<PlayerGuildState> replayedPlayerStateResult(
            PlayerStateMutationResult result
    ) {
        if (result != null && result.committed() && result.playerState() != null) {
            return TrustedResult.ok(
                    "replayed", "Replayed the committed Guild state operation.", result.playerState());
        }
        return TrustedResult.fail(
                "mutation_conflict", "The original Guild state operation did not commit.");
    }

    private TrustedResult<List<ActiveAssignment>> replayedAssignmentSetResult(
            PlayerStateMutationResult result
    ) {
        if (result != null && result.committed()) {
            return TrustedResult.ok(
                    "replayed",
                    "Replayed the committed Assignment operation.",
                    List.copyOf(result.assignments())
            );
        }
        return TrustedResult.fail(
                "mutation_conflict", "The original Assignment operation did not commit.");
    }

    private TrustedResult<List<ActiveAssignment>> replayedAssignmentProgressResult(
            AssignmentProgressMutationResult result
    ) {
        if (result != null && result.committed()) {
            return TrustedResult.ok(
                    "replayed",
                    "Replayed the committed Assignment progress operation.",
                    List.copyOf(result.assignments())
            );
        }
        return TrustedResult.fail(
                "progress_conflict", "The original Assignment progress operation did not commit.");
    }

    private TrustedResult<PlayerGuildState> replayedMembershipResult(
            MembershipMutationResult result
    ) {
        if (result != null && result.committed() && result.playerState() != null) {
            return TrustedResult.ok(
                    "replayed",
                    "Replayed the committed Guild membership operation.",
                    result.playerState()
            );
        }
        return TrustedResult.fail(
                "membership_conflict", "The original Guild membership operation did not commit.");
    }

    private boolean allowMembershipMutationPreflight(
            MembershipMutationPreflight preflight,
            UUID playerUuid,
            PlayerGuildState currentState,
            String targetGuildId,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        if (preflight == null) {
            return true;
        }
        boolean allowed;
        try {
            allowed = preflight.allow(currentState, targetGuildId);
        } catch (RuntimeException ex) {
            membershipMutationGate.end(playerUuid);
            logFailure("run Guild membership preflight", ex);
            afterChanged.accept(TrustedResult.fail(
                    "event_error", "A Guild membership event listener failed."));
            return false;
        }
        if (allowed) {
            return true;
        }
        membershipMutationGate.end(playerUuid);
        afterChanged.accept(TrustedResult.fail(
                "cancelled", "Operation was cancelled by an event listener."));
        return false;
    }

    /**
     * The operator's read of one guild shop's current offers ({@link ShopPriceReport#offers}),
     * priced from one economy snapshot at the stock just loaded.
     *
     * @param guildId the guild
     * @param afterLoaded receives the lines, or {@code unknown_guild} / {@code economy_unavailable}
     */
    public void adminShopOfferLines(String guildId, Consumer<TrustedResult<List<String>>> afterLoaded) {
        GuildDefinition guild = catalog == null ? null : catalog.guild(guildId).orElse(null);
        if (guild == null) {
            afterLoaded.accept(TrustedResult.fail("unknown_guild", "No guild " + guildId + "."));
            return;
        }
        ShopPricing pricing = shopPricing().orElse(null);
        if (pricing == null) {
            afterLoaded.accept(TrustedResult.fail(
                    "economy_unavailable", "EpicAI-Core's economy cannot price guild shops now."));
            return;
        }
        Set<Material> stockable = GuildStockRules.stockableMaterials(guild, catalog.shopCurrency());
        onMainTrusted(
                supplyStorage(repo -> new ShopStock(repo.guildStock(guild.id()), repo.guildPotionStock(guild.id()))),
                "load guild stock for the offer read",
                stock -> afterLoaded.accept(TrustedResult.ok("ok", "Loaded guild shop offers.",
                        ShopPriceReport.offers(pricing, guild, stockable, stock.materials(), stock.potions(),
                                this::bundleSize))),
                afterLoaded
        );
    }

    /**
     * The operator's read of one guild's join requirements and generated delivery Assignments
     * ({@link ShopPriceReport#work}).
     *
     * @param guildId the guild
     * @return the lines, or empty for an unknown guild
     */
    public Optional<List<String>> adminGeneratedWorkLines(String guildId) {
        return catalog == null ? Optional.empty() : catalog.guild(guildId).map(ShopPriceReport::work);
    }

    /** As {@link #adminClearAllShopStock(GuildShopListings, Consumer)}, whatever the shops have in stock. */
    public void adminClearAllShopStock(
            Consumer<TrustedResult<GuildShopClearResult>> afterCleared
    ) {
        adminClearAllShopStock(null, afterCleared);
    }

    /**
     * Deletes the stock of every Guild Shop, unless a purchase has some of it reserved. Looking and
     * deleting are one turn of the storage thread, the only one that writes stock, so nothing comes
     * between them.
     *
     * @param seen what somebody agreed to lose: when a shop has more or fewer listings by now, nothing
     *     is deleted. How many items a listing has is not compared. Null deletes whatever is there
     * @param afterCleared receives how many rows were deleted, or why none was
     */
    public void adminClearAllShopStock(
            GuildShopListings seen,
            Consumer<TrustedResult<GuildShopClearResult>> afterCleared
    ) {
        onMainTrusted(
                supplyStorage(repo -> {
                    GuildShopListings found = repo.shopListings();
                    if (found.clearRefusal() != null) {
                        return TrustedResult.<GuildShopClearResult>fail("purchase_unsettled", found.clearRefusal());
                    }
                    if (seen != null && !seen.equals(found)) {
                        return TrustedResult.<GuildShopClearResult>fail("stock_changed",
                                "A Guild Shop has more or fewer listings by now, so nothing was deleted.");
                    }
                    return TrustedResult.ok("ok", "Cleared Guild Shop stock.", repo.mutateGuildShopStock(
                            GuildRepository.ShopStockBatchAction.CLEAR_ALL,
                            null,
                            List.of(),
                            List.of(),
                            now()
                    ).cleared());
                }),
                "clear guild shop stock",
                afterCleared,
                afterCleared
        );
    }

    public void trustedMember(UUID playerUuid, Consumer<TrustedResult<PlayerGuildState>> afterLoaded) {
        if (playerUuid == null) {
            afterLoaded.accept(TrustedResult.fail("invalid_player", "Player UUID cannot be null."));
            return;
        }
        PlayerGuildState cached = stateCache.get(playerUuid);
        if (cached != null) {
            afterLoaded.accept(TrustedResult.ok("ok", "Loaded cached guild member state.", cached));
            return;
        }
        onMainTrusted(
                supplyStorage(repo -> repo.findPlayer(playerUuid)),
                "load guild member state",
                state -> {
                    if (state == null) {
                        afterLoaded.accept(TrustedResult.fail("unknown_player", "No stored guild state exists for that player."));
                    } else {
                        afterLoaded.accept(TrustedResult.ok("ok", "Loaded guild member state.", state));
                    }
                },
                afterLoaded
        );
    }

    public void trustedAssignments(UUID playerUuid, Consumer<TrustedResult<List<ActiveAssignment>>> afterLoaded) {
        if (playerUuid == null) {
            afterLoaded.accept(TrustedResult.fail("invalid_player", "Player UUID cannot be null."));
            return;
        }
        List<ActiveAssignment> cached = assignmentCache.get(playerUuid);
        if (cached != null) {
            afterLoaded.accept(TrustedResult.ok("ok", "Loaded cached guild assignments.", List.copyOf(cached)));
            return;
        }
        onMainTrusted(
                supplyStorage(repo -> repo.assignments(playerUuid)),
                "load guild assignments",
                assignments -> afterLoaded.accept(TrustedResult.ok("ok", "Loaded guild assignments.", List.copyOf(assignments))),
                afterLoaded
        );
    }

    public void trustedJoinGuild(Player player, String guildId, Consumer<TrustedResult<PlayerGuildState>> afterJoined) {
        beginTrustedJoinGuild(
                UUID.randomUUID(), null, player, guildId, null, afterJoined);
    }

    public void trustedJoinGuild(
            UUID operationId,
            Player player,
            String guildId,
            MembershipMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterJoined
    ) {
        if (operationId == null || player == null) {
            afterJoined.accept(TrustedResult.fail(
                    operationId == null ? "invalid_operation_id" : "invalid_player",
                    operationId == null
                            ? "Operation ID cannot be null."
                            : "Player cannot be null."
            ));
            return;
        }
        String fingerprint = TrustedMutationFingerprint.membership(
                "join", player.getUniqueId(), guildId);
        resolveCallerOperation(
                supplyStorage(repo -> repo.lookupMembershipCallerOperation(
                        operationId, fingerprint)),
                "look up trusted join operation",
                this::replayedMembershipResult,
                () -> beginTrustedJoinGuild(
                        operationId,
                        fingerprint,
                        player,
                        guildId,
                        preflight,
                        afterJoined
                ),
                afterJoined
        );
    }

    private void beginTrustedJoinGuild(
            UUID operationId,
            String callerFingerprint,
            Player player,
            String guildId,
            MembershipMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterJoined
    ) {
        if (player == null) {
            afterJoined.accept(TrustedResult.fail("invalid_player", "Player cannot be null."));
            return;
        }
        GuildDefinition guild = guild(guildId);
        if (guild == null) {
            afterJoined.accept(TrustedResult.fail("unknown_guild", "Unknown guild: " + guildId));
            return;
        }
        withPlayerMutationData(player, data -> {
            UUID playerUuid = player.getUniqueId();
            if (!membershipMutationGate.tryBegin(playerUuid)) {
                afterJoined.accept(TrustedResult.fail("mutation_in_progress", "A guild membership change is already in progress."));
                return;
            }
            PlayerGuildState state = data.state();
            if (state.hasGuild()) {
                membershipMutationGate.end(playerUuid);
                afterJoined.accept(TrustedResult.fail("already_in_guild", "Player already belongs to a guild."));
                return;
            }
            if (!allowMembershipMutationPreflight(
                    preflight, playerUuid, state, guild.id(), afterJoined)) {
                return;
            }
            submitMembershipMutation(
                    operationId,
                    callerFingerprint,
                    player,
                    MembershipMutation.Action.JOIN,
                    null,
                    guild,
                    List.of(),
                    result -> completeTrustedMembership(player, guild, "Joined guild.", result, afterJoined),
                    throwable -> failTrustedMembership(player, "join guild", throwable, afterJoined)
            );
        }, failure -> afterJoined.accept(TrustedResult.fail(failure.code(), failure.message())));
    }

    public void trustedSwitchGuild(Player player, String guildId, Consumer<TrustedResult<PlayerGuildState>> afterSwitched) {
        beginTrustedSwitchGuild(
                UUID.randomUUID(), null, player, guildId, null, afterSwitched);
    }

    public void trustedSwitchGuild(
            UUID operationId,
            Player player,
            String guildId,
            MembershipMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterSwitched
    ) {
        if (operationId == null || player == null) {
            afterSwitched.accept(TrustedResult.fail(
                    operationId == null ? "invalid_operation_id" : "invalid_player",
                    operationId == null
                            ? "Operation ID cannot be null."
                            : "Player cannot be null."
            ));
            return;
        }
        String fingerprint = TrustedMutationFingerprint.membership(
                "switch", player.getUniqueId(), guildId);
        resolveCallerOperation(
                supplyStorage(repo -> repo.lookupMembershipCallerOperation(
                        operationId, fingerprint)),
                "look up trusted switch operation",
                this::replayedMembershipResult,
                () -> beginTrustedSwitchGuild(
                        operationId,
                        fingerprint,
                        player,
                        guildId,
                        preflight,
                        afterSwitched
                ),
                afterSwitched
        );
    }

    private void beginTrustedSwitchGuild(
            UUID operationId,
            String callerFingerprint,
            Player player,
            String guildId,
            MembershipMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterSwitched
    ) {
        if (player == null) {
            afterSwitched.accept(TrustedResult.fail("invalid_player", "Player cannot be null."));
            return;
        }
        GuildDefinition guild = guild(guildId);
        if (guild == null) {
            afterSwitched.accept(TrustedResult.fail("unknown_guild", "Unknown guild: " + guildId));
            return;
        }
        withPlayerMutationData(player, data -> {
            UUID playerUuid = player.getUniqueId();
            if (!membershipMutationGate.tryBegin(playerUuid)) {
                afterSwitched.accept(TrustedResult.fail("mutation_in_progress", "A guild membership change is already in progress."));
                return;
            }
            PlayerGuildState state = data.state();
            if (!state.hasGuild()) {
                if (!allowMembershipMutationPreflight(
                        preflight, playerUuid, state, guild.id(), afterSwitched)) {
                    return;
                }
                submitMembershipMutation(
                        operationId,
                        callerFingerprint,
                        player,
                        MembershipMutation.Action.JOIN,
                        null,
                        guild,
                        List.of(),
                        result -> completeTrustedMembership(player, guild, "Joined guild.", result, afterSwitched),
                        throwable -> failTrustedMembership(player, "join guild", throwable, afterSwitched)
                );
                return;
            }
            if (state.guildId().equals(guild.id())) {
                if (callerFingerprint == null) {
                    membershipMutationGate.end(playerUuid);
                    afterSwitched.accept(TrustedResult.ok(
                            "ok", "Player is already in that guild.", state));
                    return;
                }
                submitMembershipCallerNoop(
                        operationId,
                        callerFingerprint,
                        playerUuid,
                        guild.id(),
                        now(),
                        result -> completeTrustedMembershipNoop(
                                player, guild.id(), result, afterSwitched),
                        throwable -> failTrustedMembership(
                                player, "record satisfied switch", throwable, afterSwitched)
                );
                return;
            }
            if (!allowMembershipMutationPreflight(
                    preflight, playerUuid, state, guild.id(), afterSwitched)) {
                return;
            }
            submitMembershipMutation(
                    operationId,
                    callerFingerprint,
                    player,
                    MembershipMutation.Action.SWITCH,
                    state.guildId(),
                    guild,
                    List.of(),
                    result -> completeTrustedMembership(player, guild, "Switched guild.", result, afterSwitched),
                    throwable -> failTrustedMembership(player, "switch guild", throwable, afterSwitched)
            );
        }, failure -> afterSwitched.accept(TrustedResult.fail(failure.code(), failure.message())));
    }

    public void trustedLeaveGuild(Player player, Consumer<TrustedResult<PlayerGuildState>> afterLeft) {
        beginTrustedLeaveGuild(UUID.randomUUID(), null, player, null, afterLeft);
    }

    public void trustedLeaveGuild(
            UUID operationId,
            Player player,
            MembershipMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterLeft
    ) {
        if (operationId == null || player == null) {
            afterLeft.accept(TrustedResult.fail(
                    operationId == null ? "invalid_operation_id" : "invalid_player",
                    operationId == null
                            ? "Operation ID cannot be null."
                            : "Player cannot be null."
            ));
            return;
        }
        String fingerprint = TrustedMutationFingerprint.membership(
                "leave", player.getUniqueId(), null);
        resolveCallerOperation(
                supplyStorage(repo -> repo.lookupMembershipCallerOperation(
                        operationId, fingerprint)),
                "look up trusted leave operation",
                this::replayedMembershipResult,
                () -> beginTrustedLeaveGuild(
                        operationId,
                        fingerprint,
                        player,
                        preflight,
                        afterLeft
                ),
                afterLeft
        );
    }

    private void beginTrustedLeaveGuild(
            UUID operationId,
            String callerFingerprint,
            Player player,
            MembershipMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterLeft
    ) {
        if (player == null) {
            afterLeft.accept(TrustedResult.fail("invalid_player", "Player cannot be null."));
            return;
        }
        withPlayerMutationData(player, data -> {
            UUID playerUuid = player.getUniqueId();
            if (!membershipMutationGate.tryBegin(playerUuid)) {
                afterLeft.accept(TrustedResult.fail("mutation_in_progress", "A guild membership change is already in progress."));
                return;
            }
            PlayerGuildState state = data.state();
            if (!state.hasGuild()) {
                membershipMutationGate.end(playerUuid);
                afterLeft.accept(TrustedResult.fail("no_guild", "Player is not in a guild."));
                return;
            }
            if (!allowMembershipMutationPreflight(
                    preflight, playerUuid, state, null, afterLeft)) {
                return;
            }
            Instant leftAt = now();
            MembershipMutation mutation = MembershipMutation.leave(
                    operationId,
                    playerUuid,
                    player.getName(),
                    state.guildId(),
                    leftAt
            );
            executeMembershipMutation(
                    mutation,
                    callerFingerprint,
                    result -> completeTrustedMembership(player, null, "Left guild.", result, afterLeft),
                    throwable -> failTrustedMembership(player, "leave guild", throwable, afterLeft)
            );
        }, failure -> afterLeft.accept(TrustedResult.fail(failure.code(), failure.message())));
    }

    public void trustedSetGuildXp(UUID playerUuid, String playerName, int guildXp, boolean resetRelatedState, Consumer<TrustedResult<PlayerGuildState>> afterChanged) {
        trustedSetGuildXp(
                playerUuid,
                playerName,
                guildXp,
                resetRelatedState,
                null,
                afterChanged
        );
    }

    public void trustedSetGuildXp(
            UUID playerUuid,
            String playerName,
            int guildXp,
            boolean resetRelatedState,
            GuildXpMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        if (playerUuid == null) {
            afterChanged.accept(TrustedResult.fail("invalid_player", "Player UUID cannot be null."));
            return;
        }
        beginPlayerProgressMutation(
                playerUuid,
                playerName,
                ignored -> Math.max(0, guildXp),
                resetRelatedState,
                true,
                preflight,
                afterChanged
        );
    }

    public void trustedSetGuildXp(
            UUID operationId,
            UUID playerUuid,
            String playerName,
            int guildXp,
            boolean resetRelatedState,
            GuildXpMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        if (operationId == null || playerUuid == null) {
            afterChanged.accept(TrustedResult.fail(
                    operationId == null ? "invalid_operation_id" : "invalid_player",
                    operationId == null
                            ? "Operation ID cannot be null."
                            : "Player UUID cannot be null."
            ));
            return;
        }
        String fingerprint = TrustedMutationFingerprint.guildXp(
                resetRelatedState ? "reset" : "set",
                playerUuid,
                Math.max(0, guildXp)
        );
        resolveCallerOperation(
                supplyStorage(repo -> repo.lookupPlayerStateCallerOperation(
                        operationId, fingerprint)),
                "look up trusted Guild XP operation",
                this::replayedPlayerStateResult,
                () -> beginPlayerProgressMutation(
                        operationId,
                        fingerprint,
                        playerUuid,
                        playerName,
                        ignored -> Math.max(0, guildXp),
                        resetRelatedState,
                        true,
                        preflight,
                        afterChanged
                ),
                afterChanged
        );
    }

    public void trustedAddGuildXp(
            UUID playerUuid,
            String playerName,
            int guildXp,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        trustedAddGuildXp(playerUuid, playerName, guildXp, null, afterChanged);
    }

    public void trustedAddGuildXp(
            UUID playerUuid,
            String playerName,
            int guildXp,
            GuildXpMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        if (playerUuid == null) {
            afterChanged.accept(TrustedResult.fail(
                    "invalid_player", "Player UUID cannot be null."));
            return;
        }
        beginPlayerProgressMutation(
                playerUuid,
                playerName,
                state -> clampGuildXp((long) state.xp() + guildXp),
                false,
                true,
                preflight,
                afterChanged
        );
    }

    public void trustedAddGuildXp(
            UUID operationId,
            UUID playerUuid,
            String playerName,
            int guildXp,
            GuildXpMutationPreflight preflight,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        if (operationId == null || playerUuid == null) {
            afterChanged.accept(TrustedResult.fail(
                    operationId == null ? "invalid_operation_id" : "invalid_player",
                    operationId == null
                            ? "Operation ID cannot be null."
                            : "Player UUID cannot be null."
            ));
            return;
        }
        String fingerprint = TrustedMutationFingerprint.guildXp(
                "add", playerUuid, guildXp);
        resolveCallerOperation(
                supplyStorage(repo -> repo.lookupPlayerStateCallerOperation(
                        operationId, fingerprint)),
                "look up trusted Guild XP delta operation",
                this::replayedPlayerStateResult,
                () -> beginPlayerProgressMutation(
                        operationId,
                        fingerprint,
                        playerUuid,
                        playerName,
                        state -> clampGuildXp((long) state.xp() + guildXp),
                        false,
                        true,
                        preflight,
                        afterChanged
                ),
                afterChanged
        );
    }

    public void trustedRerollAssignments(UUID playerUuid, Consumer<TrustedResult<List<ActiveAssignment>>> afterRerolled) {
        beginAssignmentSetMutation(playerUuid, AssignmentSetChange.REPLACE, afterRerolled);
    }

    public void trustedRerollAssignments(
            UUID operationId,
            UUID playerUuid,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterRerolled
    ) {
        trustedAssignmentSetOperation(
                operationId, playerUuid, AssignmentSetChange.REPLACE, afterRerolled);
    }

    public void trustedClearAssignments(UUID playerUuid, Consumer<TrustedResult<List<ActiveAssignment>>> afterCleared) {
        beginAssignmentSetMutation(playerUuid, AssignmentSetChange.CLEAR, afterCleared);
    }

    public void trustedClearAssignments(
            UUID operationId,
            UUID playerUuid,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterCleared
    ) {
        trustedAssignmentSetOperation(
                operationId, playerUuid, AssignmentSetChange.CLEAR, afterCleared);
    }

    private void trustedAssignmentSetOperation(
            UUID operationId,
            UUID playerUuid,
            AssignmentSetChange change,
            Consumer<TrustedResult<List<ActiveAssignment>>> completion
    ) {
        if (operationId == null || playerUuid == null) {
            completion.accept(TrustedResult.fail(
                    operationId == null ? "invalid_operation_id" : "invalid_player",
                    operationId == null
                            ? "Operation ID cannot be null."
                            : "Player UUID cannot be null."
            ));
            return;
        }
        String fingerprint = TrustedMutationFingerprint.assignmentSet(
                change == AssignmentSetChange.CLEAR ? "clear" : "reroll", playerUuid);
        resolveCallerOperation(
                supplyStorage(repo -> repo.lookupPlayerStateCallerOperation(
                        operationId, fingerprint)),
                "look up trusted Assignment-set operation",
                this::replayedAssignmentSetResult,
                () -> beginAssignmentSetMutation(
                        operationId, fingerprint, playerUuid, change, completion),
                completion
        );
    }

    public void trustedRecordProgress(
            Player player,
            TaskType type,
            Material material,
            EntityType entityType,
            String biome,
            Set<String> enchantments,
            PotionType potionType,
            int amount,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterRecorded
    ) {
        trustedRecordProgress(
                player,
                type,
                material,
                entityType,
                biome,
                enchantments,
                potionType,
                amount,
                null,
                afterRecorded
        );
    }

    public void trustedRecordProgress(
            UUID operationId,
            Player player,
            TaskType type,
            Material material,
            EntityType entityType,
            String biome,
            Set<String> enchantments,
            PotionType potionType,
            int amount,
            AssignmentProgressMutationPreflight preflight,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterRecorded
    ) {
        if (operationId == null || player == null) {
            afterRecorded.accept(TrustedResult.fail(
                    operationId == null ? "invalid_operation_id" : "invalid_player",
                    operationId == null
                            ? "Operation ID cannot be null."
                            : "Player cannot be null."
            ));
            return;
        }
        if (type == null || amount <= 0) {
            afterRecorded.accept(TrustedResult.fail(
                    "invalid_progress",
                    "Assignment progress requires a type and positive amount."
            ));
            return;
        }
        Set<String> safeEnchantments = enchantments == null ? Set.of() : enchantments;
        UUID playerUuid = player.getUniqueId();
        String fingerprint = TrustedMutationFingerprint.assignmentProgress(
                playerUuid,
                type,
                material,
                entityType,
                biome,
                safeEnchantments,
                potionType,
                amount
        );
        AssignmentProgressBuffer.Progress progress = new AssignmentProgressBuffer.Progress(
                type,
                material,
                entityType,
                biome,
                safeEnchantments,
                potionType,
                amount
        );
        resolveCallerOperation(
                supplyStorage(repo -> repo.lookupAssignmentProgressCallerOperation(
                        operationId, fingerprint)),
                "look up trusted Assignment-progress operation",
                this::replayedAssignmentProgressResult,
                () -> beginAssignmentProgressMutation(
                        operationId,
                        fingerprint,
                        player,
                        progress,
                        preflight,
                        afterRecorded
                ),
                afterRecorded
        );
    }

    public void trustedRecordProgress(
            Player player,
            TaskType type,
            Material material,
            EntityType entityType,
            String biome,
            Set<String> enchantments,
            PotionType potionType,
            int amount,
            AssignmentProgressMutationPreflight preflight,
            Consumer<TrustedResult<List<ActiveAssignment>>> afterRecorded
    ) {
        if (player == null) {
            afterRecorded.accept(TrustedResult.fail("invalid_player", "Player cannot be null."));
            return;
        }
        if (type == null || amount <= 0) {
            afterRecorded.accept(TrustedResult.fail("invalid_progress", "Assignment progress requires a type and positive amount."));
            return;
        }
        beginAssignmentProgressMutation(
                player,
                new AssignmentProgressBuffer.Progress(
                        type,
                        material,
                        entityType,
                        biome,
                        enchantments == null ? Set.of() : enchantments,
                        potionType,
                        amount
                ),
                preflight,
                afterRecorded
        );
    }

    public void trustedClaimKit(Player player, String kitId, Consumer<TrustedResult<Void>> afterClaimed) {
        trustedClaimKit(player, kitId, "trusted-api", afterClaimed);
    }

    public void trustedClaimKit(
            Player player,
            String kitId,
            String source,
            Consumer<TrustedResult<Void>> afterClaimed
    ) {
        beginTrustedKitClaim(null, player, kitId, source, afterClaimed);
    }

    public void trustedClaimKit(
            UUID operationId,
            Player player,
            String kitId,
            String source,
            Consumer<TrustedResult<Void>> afterClaimed
    ) {
        Consumer<TrustedResult<Void>> guardedCompletion =
                AtomicBenefitOrchestration.once(afterClaimed);
        resolveTrustedAtomicBenefit(
                operationId,
                player,
                AtomicBenefitReceipt.Kind.KIT_CLAIM,
                kitId,
                "Kit claim",
                () -> beginTrustedKitClaim(
                        operationId, player, kitId, source, guardedCompletion),
                guardedCompletion
        );
    }

    private void beginTrustedKitClaim(
            UUID operationId,
            Player player,
            String kitId,
            String source,
            Consumer<TrustedResult<Void>> afterClaimed
    ) {
        if (player == null) {
            afterClaimed.accept(TrustedResult.fail("invalid_player", "Player cannot be null."));
            return;
        }
        UUID playerUuid = player.getUniqueId();
        if (membershipMutationGate.isActive(playerUuid) || hydrationGate.isActive(playerUuid)) {
            afterClaimed.accept(TrustedResult.fail(
                    "mutation_in_progress", "Another guild change is already in progress."));
            return;
        }
        if (paidMembershipQuarantined.contains(playerUuid)
                || assignmentTurnInQuarantined.contains(playerUuid)
                || atomicBenefitQuarantined.contains(playerUuid)) {
            afterClaimed.accept(TrustedResult.fail(
                    "recovery_required", "Player guild state is awaiting recovery."));
            return;
        }
        if (operationId == null) {
            beginAtomicKitClaim(player, null, kitId, source, false, afterClaimed);
        } else {
            beginAtomicKitClaim(
                    operationId, player, null, kitId, source, false, afterClaimed);
        }
    }

    public void trustedActivateBoost(Player player, String boostKey, Consumer<TrustedResult<Void>> afterActivated) {
        trustedActivateBoost(player, boostKey, "trusted-api", afterActivated);
    }

    public void trustedActivateBoost(
            Player player,
            String boostKey,
            String source,
            Consumer<TrustedResult<Void>> afterActivated
    ) {
        beginTrustedBoostUse(null, player, boostKey, source, afterActivated);
    }

    public void trustedActivateBoost(
            UUID operationId,
            Player player,
            String boostKey,
            String source,
            Consumer<TrustedResult<Void>> afterActivated
    ) {
        Consumer<TrustedResult<Void>> guardedCompletion =
                AtomicBenefitOrchestration.once(afterActivated);
        resolveTrustedAtomicBenefit(
                operationId,
                player,
                AtomicBenefitReceipt.Kind.BOOST_USE,
                boostKey,
                "Boost use",
                () -> beginTrustedBoostUse(
                        operationId, player, boostKey, source, guardedCompletion),
                guardedCompletion
        );
    }

    private void beginTrustedBoostUse(
            UUID operationId,
            Player player,
            String boostKey,
            String source,
            Consumer<TrustedResult<Void>> afterActivated
    ) {
        if (player == null) {
            afterActivated.accept(TrustedResult.fail("invalid_player", "Player cannot be null."));
            return;
        }
        UUID playerUuid = player.getUniqueId();
        if (membershipMutationGate.isActive(playerUuid) || hydrationGate.isActive(playerUuid)) {
            afterActivated.accept(TrustedResult.fail(
                    "mutation_in_progress", "Another guild change is already in progress."));
            return;
        }
        if (paidMembershipQuarantined.contains(playerUuid)
                || assignmentTurnInQuarantined.contains(playerUuid)
                || atomicBenefitQuarantined.contains(playerUuid)) {
            afterActivated.accept(TrustedResult.fail(
                    "recovery_required", "Player guild state is awaiting recovery."));
            return;
        }
        if (operationId == null) {
            beginAtomicBoostUse(player, null, boostKey, source, false, afterActivated);
        } else {
            beginAtomicBoostUse(
                    operationId, player, null, boostKey, source, false, afterActivated);
        }
    }

    private void resolveTrustedAtomicBenefit(
            UUID operationId,
            Player player,
            AtomicBenefitReceipt.Kind expectedKind,
            String expectedSubject,
            String operationName,
            Runnable startNew,
            Consumer<TrustedResult<Void>> completion
    ) {
        if (operationId == null || player == null) {
            completion.accept(TrustedResult.fail(
                    operationId == null ? "invalid_operation_id" : "invalid_player",
                    operationId == null
                            ? "Operation ID cannot be null."
                            : "Player cannot be null."
            ));
            return;
        }
        String expectedFingerprint = TrustedMutationFingerprint.atomicBenefit(
                expectedKind.name(), player.getUniqueId(), expectedSubject);
        CompletableFuture<AtomicBenefitReceipt> future = supplyStorage(repo ->
                repo.atomicBenefitReceipt(operationId));
        future.whenComplete((receipt, throwable) -> runMain(() -> {
            if (throwable != null) {
                logFailure("look up trusted " + operationName, throwable);
                completion.accept(TrustedResult.fail(
                        "storage_error", "Could not verify the trusted operation ID."));
                return;
            }
            if (receipt == null) {
                startNew.run();
                return;
            }
            String storedFingerprint = TrustedMutationFingerprint.atomicBenefit(
                    receipt.kind().name(), receipt.playerId(), receipt.subject());
            if (!expectedFingerprint.equals(storedFingerprint)) {
                completion.accept(TrustedResult.fail(
                        "operation_id_conflict",
                        "That operation ID belongs to a different trusted request."
                ));
                return;
            }
            completeTrustedAtomicBenefitReplay(operationName, receipt, completion);
        }));
    }

    private void completeTrustedAtomicBenefitReplay(
            String operationName,
            AtomicBenefitReceipt receipt,
            Consumer<TrustedResult<Void>> completion
    ) {
        switch (AtomicBenefitOrchestration.trustedReplayAction(receipt)) {
            case COMPLETE_WITHOUT_PUBLICATION -> completion.accept(TrustedResult.ok(
                    "replayed", "Replayed the committed " + operationName + ".", null));
            case CANCELLED -> completion.accept(TrustedResult.fail(
                    "cancelled", "The original " + operationName + " was cancelled."));
            case IN_PROGRESS -> completion.accept(TrustedResult.fail(
                    "mutation_in_progress", "The original " + operationName + " is still in progress."));
            case RECOVERY_REQUIRED -> completion.accept(TrustedResult.fail(
                    "recovery_required", "The original " + operationName + " requires recovery."));
            case PUBLISH_AND_COMPLETE -> completion.accept(TrustedResult.fail(
                    "recovery_required", "The original " + operationName + " has an invalid replay state."));
        }
    }

    public void trustedSetPassivePerk(Player player, String guildId, String perkKey, boolean enabled, Consumer<TrustedResult<Void>> afterSet) {
        if (player == null) {
            afterSet.accept(TrustedResult.fail("invalid_player", "Player cannot be null."));
            return;
        }
        withPlayerData(player, data -> {
            PlayerGuildState state = data.state();
            if (!state.hasGuild()) {
                afterSet.accept(TrustedResult.fail("no_guild", "Player is not in a guild."));
                return;
            }
            String effectiveGuildId = guildId == null || guildId.isBlank() ? state.guildId() : guildId.toLowerCase(Locale.ROOT);
            if (!state.guildId().equals(effectiveGuildId)) {
                afterSet.accept(TrustedResult.fail("wrong_guild", "Passive perk guild does not match the player's guild."));
                return;
            }
            GuildDefinition guild = guild(effectiveGuildId);
            if (guild == null) {
                afterSet.accept(TrustedResult.fail("unknown_guild", "Stored guild is not in the current catalog."));
                return;
            }
            BuffDefinition passivePerk = guild.buffs().stream()
                    .filter(candidate -> candidate.type() == BuffType.EVENT)
                    .filter(candidate -> candidate.key().equalsIgnoreCase(
                            perkKey == null ? "" : perkKey))
                    .findFirst()
                    .orElse(null);
            if (passivePerk == null) {
                afterSet.accept(TrustedResult.fail("unknown_perk", "Unknown passive perk: " + perkKey));
                return;
            }
            if (state.level() < passivePerk.level()) {
                afterSet.accept(TrustedResult.fail(
                        "perk_locked", "Guild Level is too low for that passive perk."));
                return;
            }
            applyPassivePerkPreference(
                    player,
                    guild.id(),
                    passivePerk.key(),
                    enabled,
                    () -> {
                    },
                    afterSet
            );
        }, failure -> afterSet.accept(TrustedResult.fail(failure.code(), failure.message())));
    }

    public void trustedShopStock(String guildId, Consumer<TrustedResult<TrustedShopStock>> afterLoaded) {
        GuildDefinition guild = guild(guildId);
        if (guild == null) {
            afterLoaded.accept(TrustedResult.fail("unknown_guild", "Unknown guild: " + guildId));
            return;
        }
        onMainTrusted(
                supplyStorage(repo -> new TrustedShopStock(repo.guildStock(guild.id()), repo.guildPotionStock(guild.id()))),
                "load guild shop stock",
                stock -> afterLoaded.accept(TrustedResult.ok("ok", "Loaded guild shop stock.", stock)),
                afterLoaded
        );
    }

    public void trustedAddShopStock(String guildId, List<ItemAmount> materials, List<PotionStockEntry> potions, Consumer<TrustedResult<TrustedShopStock>> afterChanged) {
        GuildDefinition guild = guild(guildId);
        if (guild == null) {
            afterChanged.accept(TrustedResult.fail("unknown_guild", "Unknown guild: " + guildId));
            return;
        }
        List<ItemAmount> materialStock = stockableItems(materials == null ? List.of() : materials);
        List<PotionStockEntry> potionStock = potions == null ? List.of() : potions.stream().filter(entry -> entry.amount() > 0).toList();
        submitTrustedStockMutation(
                GuildRepository.ShopStockBatchAction.ADD,
                guild.id(),
                materialStock,
                potionStock,
                afterChanged
        );
    }

    public void trustedAddShopStock(
            UUID operationId,
            String callerFingerprint,
            String guildId,
            List<ItemAmount> materials,
            List<PotionStockEntry> potions,
            BooleanSupplier preflight,
            Consumer<TrustedResult<TrustedShopStock>> afterChanged
    ) {
        beginTrustedStockMutation(
                operationId,
                callerFingerprint,
                GuildRepository.ShopStockBatchAction.ADD,
                guildId,
                stockableItems(materials == null ? List.of() : materials),
                positivePotionStock(potions),
                preflight,
                result -> new TrustedShopStock(result.materials(), result.potions()),
                "Updated Guild Shop stock.",
                afterChanged
        );
    }

    public void trustedRemoveShopStock(String guildId, List<ItemAmount> materials, List<PotionStockEntry> potions, Consumer<TrustedResult<TrustedShopStock>> afterChanged) {
        GuildDefinition guild = guild(guildId);
        if (guild == null) {
            afterChanged.accept(TrustedResult.fail("unknown_guild", "Unknown guild: " + guildId));
            return;
        }
        submitTrustedStockMutation(
                GuildRepository.ShopStockBatchAction.REMOVE,
                guild.id(),
                stockableItems(materials == null ? List.of() : materials),
                potions == null ? List.of() : potions.stream().filter(entry -> entry.amount() > 0).toList(),
                afterChanged
        );
    }

    public void trustedRemoveShopStock(
            UUID operationId,
            String callerFingerprint,
            String guildId,
            List<ItemAmount> materials,
            List<PotionStockEntry> potions,
            BooleanSupplier preflight,
            Consumer<TrustedResult<TrustedShopStock>> afterChanged
    ) {
        beginTrustedStockMutation(
                operationId,
                callerFingerprint,
                GuildRepository.ShopStockBatchAction.REMOVE,
                guildId,
                stockableItems(materials == null ? List.of() : materials),
                positivePotionStock(potions),
                preflight,
                result -> new TrustedShopStock(result.materials(), result.potions()),
                "Updated Guild Shop stock.",
                afterChanged
        );
    }

    public void trustedSetShopStock(String guildId, List<ItemAmount> materials, List<PotionStockEntry> potions, Consumer<TrustedResult<TrustedShopStock>> afterChanged) {
        GuildDefinition guild = guild(guildId);
        if (guild == null) {
            afterChanged.accept(TrustedResult.fail("unknown_guild", "Unknown guild: " + guildId));
            return;
        }
        List<ItemAmount> materialStock = stockableItems(materials == null ? List.of() : materials);
        List<PotionStockEntry> potionStock = potions == null ? List.of() : potions.stream().filter(entry -> entry.amount() > 0).toList();
        submitTrustedStockMutation(
                GuildRepository.ShopStockBatchAction.SET,
                guild.id(),
                materialStock,
                potionStock,
                afterChanged
        );
    }

    public void trustedSetShopStock(
            UUID operationId,
            String callerFingerprint,
            String guildId,
            List<ItemAmount> materials,
            List<PotionStockEntry> potions,
            BooleanSupplier preflight,
            Consumer<TrustedResult<TrustedShopStock>> afterChanged
    ) {
        beginTrustedStockMutation(
                operationId,
                callerFingerprint,
                GuildRepository.ShopStockBatchAction.SET,
                guildId,
                stockableItems(materials == null ? List.of() : materials),
                positivePotionStock(potions),
                preflight,
                result -> new TrustedShopStock(result.materials(), result.potions()),
                "Updated Guild Shop stock.",
                afterChanged
        );
    }

    public void trustedClearShopStock(String guildId, Consumer<TrustedResult<TrustedShopStock>> afterChanged) {
        GuildDefinition guild = guild(guildId);
        if (guild == null) {
            afterChanged.accept(TrustedResult.fail("unknown_guild", "Unknown guild: " + guildId));
            return;
        }
        submitTrustedStockMutation(
                GuildRepository.ShopStockBatchAction.CLEAR_GUILD,
                guild.id(),
                List.of(),
                List.of(),
                afterChanged
        );
    }

    public void trustedClearShopStock(
            UUID operationId,
            String callerFingerprint,
            String guildId,
            BooleanSupplier preflight,
            Consumer<TrustedResult<TrustedShopStock>> afterChanged
    ) {
        beginTrustedStockMutation(
                operationId,
                callerFingerprint,
                GuildRepository.ShopStockBatchAction.CLEAR_GUILD,
                guildId,
                List.of(),
                List.of(),
                preflight,
                result -> new TrustedShopStock(result.materials(), result.potions()),
                "Cleared Guild Shop stock.",
                afterChanged
        );
    }

    public void trustedClearAllShopStock(Consumer<TrustedResult<GuildShopClearResult>> afterCleared) {
        onMainTrusted(
                supplyStorage(repo -> repo.mutateGuildShopStock(
                        GuildRepository.ShopStockBatchAction.CLEAR_ALL,
                        null,
                        List.of(),
                        List.of(),
                        now()
                )),
                "clear all guild shop stock",
                result -> afterCleared.accept(TrustedResult.ok(
                        "ok",
                        "Cleared all guild shop stock.",
                        result.cleared()
                )),
                afterCleared
        );
    }

    public void trustedClearAllShopStock(
            UUID operationId,
            String callerFingerprint,
            BooleanSupplier preflight,
            Consumer<TrustedResult<GuildShopClearResult>> afterCleared
    ) {
        beginTrustedStockMutation(
                operationId,
                callerFingerprint,
                GuildRepository.ShopStockBatchAction.CLEAR_ALL,
                null,
                List.of(),
                List.of(),
                preflight,
                GuildRepository.ShopStockBatchResult::cleared,
                "Cleared all Guild Shop stock.",
                afterCleared
        );
    }

    private List<PotionStockEntry> positivePotionStock(List<PotionStockEntry> potions) {
        return potions == null
                ? List.of()
                : potions.stream().filter(entry -> entry.amount() > 0).toList();
    }

    private <T> void beginTrustedStockMutation(
            UUID operationId,
            String callerFingerprint,
            GuildRepository.ShopStockBatchAction action,
            String guildId,
            List<ItemAmount> materials,
            List<PotionStockEntry> potions,
            BooleanSupplier preflight,
            Function<GuildRepository.ShopStockBatchResult, T> valueMapper,
            String successMessage,
            Consumer<TrustedResult<T>> afterChanged
    ) {
        if (operationId == null || callerFingerprint == null || callerFingerprint.isBlank()) {
            afterChanged.accept(TrustedResult.fail(
                    operationId == null ? "invalid_operation_id" : "invalid_operation",
                    operationId == null
                            ? "Operation ID cannot be null."
                            : "Trusted stock operation fingerprint cannot be blank."
            ));
            return;
        }
        supplyStorage(repo -> repo.trustedShopStockOperation(
                operationId, callerFingerprint)).whenComplete((lookup, throwable) -> runMain(() -> {
            if (throwable != null || lookup == null) {
                if (throwable != null) {
                    logFailure("look up trusted Guild Shop stock operation", throwable);
                }
                afterChanged.accept(TrustedResult.fail(
                        "storage_error", "Could not verify the trusted operation ID."));
                return;
            }
            switch (lookup.outcome()) {
                case APPLIED, REPLAYED -> afterChanged.accept(TrustedResult.ok(
                        "replayed",
                        "Replayed the committed Guild Shop stock operation.",
                        valueMapper.apply(lookup.stock())
                ));
                case OPERATION_ID_CONFLICT -> afterChanged.accept(TrustedResult.fail(
                        "operation_id_conflict",
                        "That operation ID belongs to a different trusted request."
                ));
                case NOT_FOUND -> startTrustedStockMutation(
                        operationId,
                        callerFingerprint,
                        action,
                        guildId,
                        materials,
                        potions,
                        preflight,
                        valueMapper,
                        successMessage,
                        afterChanged
                );
            }
        }));
    }

    private <T> void startTrustedStockMutation(
            UUID operationId,
            String callerFingerprint,
            GuildRepository.ShopStockBatchAction action,
            String guildId,
            List<ItemAmount> materials,
            List<PotionStockEntry> potions,
            BooleanSupplier preflight,
            Function<GuildRepository.ShopStockBatchResult, T> valueMapper,
            String successMessage,
            Consumer<TrustedResult<T>> afterChanged
    ) {
        String effectiveGuildId = guildId;
        if (action != GuildRepository.ShopStockBatchAction.CLEAR_ALL) {
            GuildDefinition guild = guild(guildId);
            if (guild == null) {
                afterChanged.accept(TrustedResult.fail(
                        "unknown_guild", "Unknown guild: " + guildId));
                return;
            }
            effectiveGuildId = guild.id();
        }
        if (!trustedStockOperationsInProgress.add(operationId)) {
            afterChanged.accept(TrustedResult.fail(
                    "mutation_in_progress", "That Guild Shop stock operation is already in progress."));
            return;
        }
        try {
            if (preflight != null && !preflight.getAsBoolean()) {
                trustedStockOperationsInProgress.remove(operationId);
                afterChanged.accept(TrustedResult.fail(
                        "cancelled", "Operation was cancelled by an event listener."));
                return;
            }
            TrustedShopStockMutation mutation = new TrustedShopStockMutation(
                    operationId,
                    callerFingerprint,
                    action,
                    effectiveGuildId,
                    materials,
                    potions,
                    now()
            );
            submitTrustedStockMutationAttempt(
                    mutation, true, valueMapper, successMessage, afterChanged);
        } catch (RuntimeException ex) {
            trustedStockOperationsInProgress.remove(operationId);
            logFailure("run Guild Shop stock preflight", ex);
            afterChanged.accept(TrustedResult.fail(
                    "event_error", "A Guild Shop stock event listener failed."));
        }
    }

    private <T> void submitTrustedStockMutationAttempt(
            TrustedShopStockMutation mutation,
            boolean retry,
            Function<GuildRepository.ShopStockBatchResult, T> valueMapper,
            String successMessage,
            Consumer<TrustedResult<T>> afterChanged
    ) {
        supplyStorage(repo -> repo.mutateGuildShopStock(mutation))
                .whenComplete((result, throwable) -> {
                    if (throwable != null && retry) {
                        submitTrustedStockMutationAttempt(
                                mutation, false, valueMapper, successMessage, afterChanged);
                        return;
                    }
                    runMain(() -> {
                        trustedStockOperationsInProgress.remove(mutation.operationId());
                        if (throwable != null || result == null) {
                            if (throwable != null) {
                                logFailure("atomically change trusted Guild Shop stock", throwable);
                            }
                            afterChanged.accept(TrustedResult.fail(
                                    "storage_error", "Could not save Guild Shop stock."));
                            return;
                        }
                        if (!result.committed()) {
                            afterChanged.accept(TrustedResult.fail(
                                    "operation_id_conflict",
                                    "That operation ID belongs to a different trusted request."
                            ));
                            return;
                        }
                        afterChanged.accept(TrustedResult.ok(
                                "ok", successMessage, valueMapper.apply(result.stock())));
                    });
                });
    }

    private void submitTrustedStockMutation(
            GuildRepository.ShopStockBatchAction action,
            String guildId,
            List<ItemAmount> materials,
            List<PotionStockEntry> potions,
            Consumer<TrustedResult<TrustedShopStock>> afterChanged
    ) {
        onMainTrusted(
                supplyStorage(repo -> repo.mutateGuildShopStock(
                        action,
                        guildId,
                        materials,
                        potions,
                        now()
                )),
                "atomically change guild shop stock",
                result -> afterChanged.accept(TrustedResult.ok(
                        "ok",
                        "Updated Guild Shop stock.",
                        new TrustedShopStock(result.materials(), result.potions())
                )),
                afterChanged
        );
    }

    private GuildDefinition guild(String guildId) {
        if (catalog == null || guildId == null || guildId.isBlank()) {
            return null;
        }
        return catalog.guild(guildId).orElse(null);
    }

    private void beginPlayerJoinOrSwitch(
            Player player,
            PlayerGuildState previousState,
            GuildDefinition targetGuild,
            MembershipMutation.Action action,
            InventoryPaymentPlanner.PaymentPlan payment
    ) {
        List<ItemAmount> stockCredit = stockableItems(payment.removedItems());
        if (payment.removedItems().isEmpty()) {
            submitMembershipMutation(
                    player,
                    action,
                    action == MembershipMutation.Action.SWITCH ? previousState.guildId() : null,
                    targetGuild,
                    stockCredit,
                    result -> completePlayerJoinOrSwitch(player, targetGuild, action, result, null, false),
                    throwable -> failPlayerMembershipMutation(player, "change guild membership", throwable)
            );
            return;
        }
        preparePaidMembershipMutation(player, previousState, targetGuild, action, payment, stockCredit);
    }

    private void preparePaidMembershipMutation(
            Player player,
            PlayerGuildState previousState,
            GuildDefinition targetGuild,
            MembershipMutation.Action action,
            InventoryPaymentPlanner.PaymentPlan payment,
            List<ItemAmount> stockCredit
    ) {
        UUID operationId = UUID.randomUUID();
        UUID playerUuid = player.getUniqueId();
        String playerName = player.getName();
        Instant occurredAt = now();
        Instant expiresAt = occurredAt.plus(catalog.assignmentDuration());
        AtomicReference<MembershipMutation> preparedMutation = new AtomicReference<>();
        CompletableFuture<PaidMembershipReceiptPrepareResult> future = supplyStorage(repo -> {
            Map<Material, Integer> selectionStock = stockAfterCredit(
                    repo.guildStock(targetGuild.id()), stockCredit);
            List<TaskDefinition> selected = AssignmentSelector.selectStockAware(
                    targetGuild.tasks(),
                    catalog.assignmentCount(),
                    1,
                    random,
                    selectionStock,
                    repo.guildPotionStock(targetGuild.id())
            );
            MembershipMutation mutation = switch (action) {
                case JOIN -> MembershipMutation.join(
                        operationId,
                        playerUuid,
                        playerName,
                        targetGuild.id(),
                        stockCredit,
                        selected,
                        occurredAt,
                        expiresAt,
                        occurredAt
                );
                case SWITCH -> MembershipMutation.switchGuild(
                        operationId,
                        playerUuid,
                        playerName,
                        previousState.guildId(),
                        targetGuild.id(),
                        stockCredit,
                        selected,
                        occurredAt,
                        expiresAt,
                        occurredAt
                );
                case LEAVE -> throw new IllegalArgumentException("Paid membership cannot leave a guild");
            };
            preparedMutation.set(mutation);
            return repo.preparePaidMembershipReceipt(mutation, payment.removedItems(), occurredAt);
        });
        completePaidPrepareAttempt(
                future,
                preparedMutation,
                player,
                targetGuild,
                action,
                payment
        );
    }

    private void completePaidPrepareAttempt(
            CompletableFuture<PaidMembershipReceiptPrepareResult> future,
            AtomicReference<MembershipMutation> preparedMutation,
            Player player,
            GuildDefinition targetGuild,
            MembershipMutation.Action action,
            InventoryPaymentPlanner.PaymentPlan payment
    ) {
        future.whenComplete((result, throwable) -> {
            MembershipMutation mutation = preparedMutation.get();
            if (throwable != null && mutation != null) {
                supplyStorage(repo -> repo.preparePaidMembershipReceipt(
                        mutation, payment.removedItems(), mutation.occurredAt()))
                        .whenComplete((retryResult, retryThrowable) -> runMain(() ->
                                handlePaidPrepareResult(
                                        player,
                                        targetGuild,
                                        action,
                                        payment,
                                        retryResult,
                                        retryThrowable
                                )));
                return;
            }
            runMain(() -> handlePaidPrepareResult(
                    player, targetGuild, action, payment, result, throwable));
        });
    }

    private void handlePaidPrepareResult(
            Player player,
            GuildDefinition targetGuild,
            MembershipMutation.Action action,
            InventoryPaymentPlanner.PaymentPlan payment,
            PaidMembershipReceiptPrepareResult result,
            Throwable throwable
    ) {
        if (throwable != null) {
            failPaidMembershipMutation(player, "prepare paid guild membership", throwable);
            return;
        }
        boolean prepared = result != null && (result.outcome()
                == PaidMembershipReceiptPrepareResult.Outcome.PREPARED
                || result.outcome() == PaidMembershipReceiptPrepareResult.Outcome.REPLAYED);
        if (!prepared || result.receipt() == null) {
            membershipMutationGate.end(player.getUniqueId());
            if (sameConnectedPlayer(player)) {
                if (result != null && result.outcome()
                        == PaidMembershipReceiptPrepareResult.Outcome.PLAYER_HAS_UNSETTLED) {
                    player.sendMessage(Component.text(
                            "A previous guild payment is still being recovered. Reconnect before changing guilds again.",
                            NamedTextColor.YELLOW
                    ));
                } else {
                    reconcileMembershipState(player);
                    player.sendMessage(Component.text(
                            "Your guild membership changed before payment was reserved. Please try again.",
                            NamedTextColor.RED
                    ));
                }
            }
            return;
        }
        PaidMembershipReceipt receipt = result.receipt();
        if (receipt.state() != PaidMembershipReceipt.State.PREPARED) {
            membershipMutationGate.end(player.getUniqueId());
            if (sameConnectedPlayer(player)) {
                reconcileMembershipState(player);
            }
            return;
        }
        if (!sameConnectedPlayer(player)) {
            cancelPreparedPaidMembershipReceipt(player, receipt.operationId(), () ->
                    membershipMutationGate.end(player.getUniqueId()));
            return;
        }
        if (MutationBoundaryHolds.held(
                plugin, MutationBoundary.PAID_MEMBERSHIP_PREPARED, player, receipt.operationId(), null)) {
            return;
        }
        beginApplyingPaidMembership(player, targetGuild, action, payment, receipt);
    }

    private void beginApplyingPaidMembership(
            Player player,
            GuildDefinition targetGuild,
            MembershipMutation.Action action,
            InventoryPaymentPlanner.PaymentPlan payment,
            PaidMembershipReceipt receipt
    ) {
        CompletableFuture<PaidMembershipReceipt> future = supplyStorage(
                repo -> repo.markPaidMembershipReceiptApplying(receipt.operationId(), now()));
        completeApplyingPaidMembershipAttempt(
                future, player, targetGuild, action, payment, receipt.operationId(), true);
    }

    private void completeApplyingPaidMembershipAttempt(
            CompletableFuture<PaidMembershipReceipt> future,
            Player player,
            GuildDefinition targetGuild,
            MembershipMutation.Action action,
            InventoryPaymentPlanner.PaymentPlan payment,
            UUID operationId,
            boolean retry
    ) {
        future.whenComplete((receipt, throwable) -> {
            if (throwable != null && retry) {
                completeApplyingPaidMembershipAttempt(
                        supplyStorage(repo -> repo.markPaidMembershipReceiptApplying(operationId, now())),
                        player,
                        targetGuild,
                        action,
                        payment,
                        operationId,
                        false
                );
                return;
            }
            runMain(() -> {
                if (throwable != null) {
                    failPaidMembershipMutation(player, "start paid guild inventory boundary", throwable);
                    return;
                }
                if (receipt == null || receipt.state() != PaidMembershipReceipt.State.APPLYING) {
                    failPaidMembershipMutation(
                            player,
                            "start paid guild inventory boundary",
                            new IllegalStateException("Paid membership receipt did not enter APPLYING")
                    );
                    return;
                }
                if (!sameConnectedPlayer(player)) {
                    cancelPreparedPaidMembershipReceipt(
                            player,
                            operationId,
                            () -> membershipMutationGate.end(player.getUniqueId())
                    );
                    return;
                }
                applyPaidMembershipInventory(player, targetGuild, action, payment, receipt);
            });
        });
    }

    private void applyPaidMembershipInventory(
            Player player,
            GuildDefinition targetGuild,
            MembershipMutation.Action action,
            InventoryPaymentPlanner.PaymentPlan payment,
            PaidMembershipReceipt receipt
    ) {
        PaidMembershipMarker marker = paidMembershipMarker(player);
        if (marker.present()) {
            cancelPreparedPaidMembershipReceipt(player, receipt.operationId(), () -> {
                membershipMutationGate.end(player.getUniqueId());
                quarantinePaidMembership(player, "another paid-membership marker is already present", null);
            });
            return;
        }
        ItemStack[] liveContents = player.getInventory().getStorageContents();
        InventoryPaymentPlanner.ApplicationResult application = payment.apply(liveContents);
        if (!application.applied()) {
            cancelPreparedPaidMembershipReceipt(player, receipt.operationId(), () -> {
                membershipMutationGate.end(player.getUniqueId());
                if (sameConnectedPlayer(player)) {
                    player.sendMessage(Component.text(
                            "Your inventory changed while the guild payment was being prepared. Nothing was taken; try again.",
                            NamedTextColor.YELLOW
                    ));
                }
            });
            return;
        }

        ItemStack[] originalContents = cloneStorageContents(liveContents);
        boolean inventoryApplied = false;
        try {
            setPaidMembershipMarker(player, receipt.operationId());
            player.getInventory().setStorageContents(application.updatedContents());
            inventoryApplied = true;
        } catch (RuntimeException ex) {
            boolean restored = false;
            try {
                player.getInventory().setStorageContents(originalContents);
                clearPaidMembershipMarker(player);
                restored = true;
            } catch (RuntimeException rollbackFailure) {
                ex.addSuppressed(rollbackFailure);
            }
            if (restored) {
                cancelPreparedPaidMembershipReceipt(player, receipt.operationId(), () ->
                        failPaidMembershipMutation(player, "apply paid guild inventory debit", ex));
            } else {
                markPaidMembershipQuarantinedInPlayerData(player, receipt.operationId(), ex);
                membershipMutationGate.end(player.getUniqueId());
                quarantinePaidMembership(player, "paid guild inventory rollback was incomplete", ex);
            }
            return;
        }

        if (inventoryApplied) {
            try {
                repository.markPaidMembershipReceiptDebited(receipt.operationId(), now());
            } catch (RuntimeException firstFailure) {
                try {
                    repository.markPaidMembershipReceiptDebited(receipt.operationId(), now());
                } catch (RuntimeException retryFailure) {
                    firstFailure.addSuppressed(retryFailure);
                    membershipMutationGate.end(player.getUniqueId());
                    quarantinePaidMembership(
                            player,
                            "could not durably confirm the exact paid guild inventory debit",
                            firstFailure
                    );
                    return;
                }
            }
            boolean debitSaved;
            try {
                player.saveData();
                debitSaved = true;
            } catch (RuntimeException ex) {
                debitSaved = false;
                logFailure("request paid guild player-data save; receipt recovery remains active", ex);
            }
            if (MutationBoundaryHolds.held(
                    plugin, MutationBoundary.PAID_MEMBERSHIP_DEBITED, player, receipt.operationId(), null)) {
                return;
            }
            advancePaidMembershipReceipt(player, targetGuild, action, receipt.operationId(), debitSaved);
        }
    }

    /**
     * Commits a debited paid join or switch.
     *
     * @param debitSaved whether the player-data save after the debit returned normally, the same
     *     confirmation an Atomic benefit's commit rests on; only then is the committed receipt
     *     settled in this session (see {@link #settleCommittedPaidMembershipInSession})
     */
    private void advancePaidMembershipReceipt(
            Player player,
            GuildDefinition targetGuild,
            MembershipMutation.Action action,
            UUID operationId,
            boolean debitSaved
    ) {
        CompletableFuture<PaidMembershipReceiptFinalizationResult> future = supplyStorage(
                repo -> repo.finalizePaidMembershipReceipt(operationId, now()));
        completePaidFinalizationAttempt(future, player, targetGuild, action, operationId, true, debitSaved);
    }

    private void completePaidFinalizationAttempt(
            CompletableFuture<PaidMembershipReceiptFinalizationResult> future,
            Player player,
            GuildDefinition targetGuild,
            MembershipMutation.Action action,
            UUID operationId,
            boolean retry,
            boolean debitSaved
    ) {
        future.whenComplete((result, throwable) -> {
            if (throwable != null && retry) {
                CompletableFuture<PaidMembershipReceiptFinalizationResult> replay = supplyStorage(
                        repo -> repo.finalizePaidMembershipReceipt(operationId, now()));
                completePaidFinalizationAttempt(
                        replay, player, targetGuild, action, operationId, false, debitSaved);
                return;
            }
            runMain(() -> {
                if (throwable != null) {
                    failPaidMembershipMutation(player, "finalize paid guild membership", throwable);
                    return;
                }
                if (result == null || !result.committed() || result.membershipResult() == null) {
                    failPaidMembershipMutation(
                            player,
                            "finalize paid guild membership",
                            new IllegalStateException("Paid membership receipt did not commit: "
                                    + (result == null ? "missing result" : result.outcome()))
                    );
                    return;
                }
                completePlayerJoinOrSwitch(
                        player, targetGuild, action, result.membershipResult(), operationId, debitSaved);
            });
        });
    }

    /**
     * Settles a paid join or switch in the session that paid it, so that the player may use the
     * guild at once instead of after the next login. It runs only once the receipt has committed,
     * the live marker names this operation and the debit's player-data save returned normally:
     * the receipt is settled in SQLite, then the marker is cleared and the player data saved.
     * A failure at any step leaves the next login's recovery to finish it, as before
     * ({@link PaidMembershipRecoveryPolicy}: a committed receipt with its marker is settled, a
     * settled receipt whose marker survived has the marker cleared), so nothing is settled twice
     * and a debit is never forgotten. Server thread.
     */
    private void settleCommittedPaidMembershipInSession(Player player, UUID operationId) {
        UUID playerUuid = player.getUniqueId();
        if (!sameConnectedPlayer(player) || !operationId.equals(provisionalPaidMembershipOperations.get(playerUuid))) {
            return;
        }
        CompletableFuture<PaidMembershipReceipt> future = supplyStorage(
                repo -> repo.settlePaidMembershipReceipt(operationId, now()));
        future.whenComplete((receipt, throwable) -> runMain(() -> {
            if (throwable != null || receipt == null || receipt.state() != PaidMembershipReceipt.State.SETTLED) {
                if (throwable != null) {
                    logFailure("settle paid guild membership in session; the next login settles it", throwable);
                }
                return;
            }
            if (!sameConnectedPlayer(player)
                    || !operationId.equals(provisionalPaidMembershipOperations.get(playerUuid))) {
                return;
            }
            PaidMembershipMarker marker = paidMembershipMarker(player);
            if (!marker.present() || marker.malformed() || !operationId.equals(marker.operationId())) {
                return;
            }
            provisionalPaidMembershipOperations.remove(playerUuid);
            clearPaidMembershipMarkerAndSave(player);
        }));
    }

    /**
     * Settles a committed Kit claim, Boost use or shop purchase in the session that made it, so
     * that it no longer holds back the player's membership changes until the next login. An Atomic
     * benefit commits only after its player-data save returned normally
     * ({@link #persistAtomicBenefitPlayerData}, which records the verified watermark), so it is
     * settled here when {@link AtomicBenefitOrchestration#settlesInSession} allows it. Any
     * failure leaves it {@code COMMITTED} for the next login's recovery
     * ({@link AtomicBenefitRecoveryPolicy}: a committed receipt whose watermark was saved is
     * settled there); a settled receipt is only loaded, so nothing is settled or applied twice.
     * Server thread; the settle itself runs on the storage thread.
     */
    private void settleCommittedAtomicBenefitInSession(Player player, AtomicBenefitReceipt committed) {
        if (committed == null) {
            return;
        }
        AtomicBenefitMarker marker = atomicBenefitMarker(player);
        if (!AtomicBenefitOrchestration.settlesInSession(
                committed,
                sameConnectedPlayer(player),
                verifiedAtomicBenefitWatermarks.getOrDefault(player.getUniqueId(), 0L),
                marker.sequenceOrZero(),
                marker.malformed())) {
            return;
        }
        supplyStorage(repo -> repo.settleAtomicBenefitReceipt(committed.operationId(), now()))
                .whenComplete((settled, throwable) -> {
                    if (throwable != null) {
                        logFailure("settle an atomic guild benefit in session; the next login settles it", throwable);
                    }
                });
    }

    private void completePlayerJoinOrSwitch(
            Player player,
            GuildDefinition targetGuild,
            MembershipMutation.Action action,
            MembershipMutationResult result,
            UUID expectedPaidOperationId,
            boolean settlePaidInSession
    ) {
        UUID playerUuid = player.getUniqueId();
        membershipMutationGate.end(playerUuid);
        if (!result.committed() || result.playerState() == null
                || !membershipResultMatches(result, targetGuild.id())) {
            if (sameConnectedPlayer(player)) {
                reconcileMembershipState(player);
                player.sendMessage(Component.text(membershipConflictMessage(result.outcome()), NamedTextColor.RED));
            }
            return;
        }
        if (!sameConnectedPlayer(player)) {
            return;
        }
        if (expectedPaidOperationId != null) {
            PaidMembershipMarker marker = paidMembershipMarker(player);
            if (!marker.present() || marker.malformed()
                    || !expectedPaidOperationId.equals(marker.operationId())) {
                quarantinePaidMembership(player, "committed guild payment lost its player marker", null);
                return;
            }
            provisionalPaidMembershipOperations.put(playerUuid, marker.operationId());
        }
        cacheCommittedMembership(player, result);
        if (expectedPaidOperationId != null && settlePaidInSession) {
            settleCommittedPaidMembershipInSession(player, expectedPaidOperationId);
        }
        if (!result.assignments().isEmpty()) {
            sendAssignmentNotice(player, "assignment-issued", result.assignments());
        }
        openMemberMenuIfOnline(player, targetGuild, result.assignments());
        messages.send(player, action == MembershipMutation.Action.JOIN ? "join-success" : "switch-success",
                Map.of("guild", targetGuild.name()));
        announceGuildJoin(player, targetGuild);
    }

    private void cancelPreparedPaidMembershipReceipt(
            Player player,
            UUID operationId,
            Runnable afterCancelled
    ) {
        CompletableFuture<PaidMembershipReceipt> future = supplyStorage(
                repo -> repo.cancelPaidMembershipReceipt(operationId, now()));
        future.whenComplete((receipt, throwable) -> {
            if (throwable != null) {
                supplyStorage(repo -> repo.cancelPaidMembershipReceipt(operationId, now()))
                        .whenComplete((retryReceipt, retryThrowable) -> runMain(() -> {
                            if (retryThrowable != null) {
                                membershipMutationGate.end(player.getUniqueId());
                                if (sameConnectedPlayer(player)) {
                                    quarantinePaidMembership(
                                            player,
                                            "could not cancel prepared paid guild membership",
                                            retryThrowable
                                    );
                                } else {
                                    logFailure("cancel prepared paid guild membership", retryThrowable);
                                }
                                return;
                            }
                            afterCancelled.run();
                        }));
                return;
            }
            runMain(afterCancelled);
        });
    }

    private void failPaidMembershipMutation(Player player, String operation, Throwable throwable) {
        membershipMutationGate.end(player.getUniqueId());
        if (sameConnectedPlayer(player)) {
            player.sendMessage(Component.text(
                    "Could not finish the guild payment yet. Your receipt is saved and recovery is running.",
                    NamedTextColor.RED
            ));
            reconcileMembershipState(player);
        }
        logFailure(operation, throwable);
    }

    private void submitMembershipMutation(
            Player player,
            MembershipMutation.Action action,
            String expectedGuildId,
            GuildDefinition targetGuild,
            List<ItemAmount> stockCredit,
            Consumer<MembershipMutationResult> success,
            Consumer<Throwable> failure
    ) {
        submitMembershipMutation(
                UUID.randomUUID(),
                null,
                player,
                action,
                expectedGuildId,
                targetGuild,
                stockCredit,
                success,
                failure
        );
    }

    private void submitMembershipMutation(
            UUID operationId,
            String callerFingerprint,
            Player player,
            MembershipMutation.Action action,
            String expectedGuildId,
            GuildDefinition targetGuild,
            List<ItemAmount> stockCredit,
            Consumer<MembershipMutationResult> success,
            Consumer<Throwable> failure
    ) {
        UUID playerUuid = player.getUniqueId();
        String playerName = player.getName();
        Instant occurredAt = now();
        Instant expiresAt = occurredAt.plus(catalog.assignmentDuration());
        AtomicReference<MembershipMutation> preparedMutation = new AtomicReference<>();
        CompletableFuture<MembershipMutationResult> future = supplyStorage(repo -> {
            Map<Material, Integer> selectionStock = stockAfterCredit(repo.guildStock(targetGuild.id()), stockCredit);
            List<TaskDefinition> selected = AssignmentSelector.selectStockAware(
                    targetGuild.tasks(),
                    catalog.assignmentCount(),
                    1,
                    random,
                    selectionStock,
                    repo.guildPotionStock(targetGuild.id())
            );
            MembershipMutation mutation = switch (action) {
                case JOIN -> MembershipMutation.join(
                        operationId,
                        playerUuid,
                        playerName,
                        targetGuild.id(),
                        stockCredit,
                        selected,
                        occurredAt,
                        expiresAt,
                        occurredAt
                );
                case SWITCH -> MembershipMutation.switchGuild(
                        operationId,
                        playerUuid,
                        playerName,
                        expectedGuildId,
                        targetGuild.id(),
                        stockCredit,
                        selected,
                        occurredAt,
                        expiresAt,
                        occurredAt
                );
                case LEAVE -> throw new IllegalArgumentException("Leave mutations do not issue assignments");
            };
            preparedMutation.set(mutation);
            return callerFingerprint == null
                    ? repo.mutateMembership(mutation)
                    : repo.mutateMembershipForCaller(mutation, callerFingerprint);
        });
        completeMembershipMutationAttempt(
                future, preparedMutation, callerFingerprint, success, failure);
    }

    private Map<Material, Integer> stockAfterCredit(Map<Material, Integer> current, List<ItemAmount> credit) {
        Map<Material, Integer> stock = new LinkedHashMap<>(current);
        for (ItemAmount item : credit) {
            stock.compute(item.material(), (material, amount) -> (int) Math.min(
                    Integer.MAX_VALUE,
                    (long) (amount == null ? 0 : amount) + item.amount()
            ));
        }
        return Map.copyOf(stock);
    }

    private void executeMembershipMutation(
            MembershipMutation mutation,
            Consumer<MembershipMutationResult> success,
            Consumer<Throwable> failure
    ) {
        executeMembershipMutation(mutation, null, success, failure);
    }

    private void executeMembershipMutation(
            MembershipMutation mutation,
            String callerFingerprint,
            Consumer<MembershipMutationResult> success,
            Consumer<Throwable> failure
    ) {
        AtomicReference<MembershipMutation> preparedMutation = new AtomicReference<>(mutation);
        completeMembershipMutationAttempt(
                supplyStorage(repo -> callerFingerprint == null
                        ? repo.mutateMembership(mutation)
                        : repo.mutateMembershipForCaller(mutation, callerFingerprint)),
                preparedMutation,
                callerFingerprint,
                success,
                failure
        );
    }

    private void submitMembershipCallerNoop(
            UUID operationId,
            String callerFingerprint,
            UUID playerUuid,
            String expectedGuildId,
            Instant occurredAt,
            Consumer<MembershipMutationResult> success,
            Consumer<Throwable> failure
    ) {
        submitMembershipCallerNoopAttempt(
                operationId,
                callerFingerprint,
                playerUuid,
                expectedGuildId,
                occurredAt,
                true,
                success,
                failure
        );
    }

    private void submitMembershipCallerNoopAttempt(
            UUID operationId,
            String callerFingerprint,
            UUID playerUuid,
            String expectedGuildId,
            Instant occurredAt,
            boolean retry,
            Consumer<MembershipMutationResult> success,
            Consumer<Throwable> failure
    ) {
        supplyStorage(repo -> repo.recordMembershipCallerNoop(
                operationId,
                callerFingerprint,
                playerUuid,
                expectedGuildId,
                occurredAt
        )).whenComplete((result, throwable) -> {
            if (throwable != null && retry) {
                submitMembershipCallerNoopAttempt(
                        operationId,
                        callerFingerprint,
                        playerUuid,
                        expectedGuildId,
                        occurredAt,
                        false,
                        success,
                        failure
                );
                return;
            }
            runMain(() -> {
                if (throwable != null) {
                    failure.accept(throwable);
                } else {
                    success.accept(result);
                }
            });
        });
    }

    private void completeTrustedMembershipNoop(
            Player player,
            String expectedGuildId,
            MembershipMutationResult result,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        membershipMutationGate.end(player.getUniqueId());
        if (result == null
                || !result.committed()
                || result.playerState() == null
                || !result.playerState().hasGuild()
                || !result.playerState().guildId().equalsIgnoreCase(expectedGuildId)) {
            try {
                reconcileMembershipState(player);
            } catch (RuntimeException ex) {
                logFailure("reconcile satisfied trusted Guild switch", ex);
            }
            String code = result != null
                    && result.outcome() == MembershipMutationResult.Outcome.OPERATION_ID_CONFLICT
                    ? "operation_id_conflict"
                    : "membership_conflict";
            afterChanged.accept(TrustedResult.fail(
                    code, "Guild membership changed before the satisfied switch was recorded."));
            return;
        }
        try {
            cacheCommittedMembership(player, result);
        } catch (RuntimeException ex) {
            logFailure("publish satisfied trusted Guild switch", ex);
        }
        afterChanged.accept(TrustedResult.ok(
                "ok", "Player is already in that guild.", result.playerState()));
    }

    private void completeMembershipMutationAttempt(
            CompletableFuture<MembershipMutationResult> future,
            AtomicReference<MembershipMutation> preparedMutation,
            String callerFingerprint,
            Consumer<MembershipMutationResult> success,
            Consumer<Throwable> failure
    ) {
        future.whenComplete((result, throwable) -> {
            MembershipMutation mutation = preparedMutation.get();
            if (throwable != null && mutation != null) {
                supplyStorage(repo -> callerFingerprint == null
                        ? repo.mutateMembership(mutation)
                        : repo.mutateMembershipForCaller(mutation, callerFingerprint))
                        .whenComplete((retryResult, retryThrowable) -> runMain(() -> {
                            if (retryThrowable != null) {
                                failure.accept(retryThrowable);
                            } else {
                                success.accept(retryResult);
                            }
                        }));
                return;
            }
            runMain(() -> {
                if (throwable != null) {
                    failure.accept(throwable);
                } else {
                    success.accept(result);
                }
            });
        });
    }

    private void completePlayerLeave(
            Player player,
            PlayerGuildState previousState,
            GuildDefinition previousGuild,
            MembershipMutationResult result
    ) {
        UUID playerUuid = player.getUniqueId();
        membershipMutationGate.end(playerUuid);
        if (!result.committed() || result.playerState() == null) {
            reconcileMembershipState(player);
            if (sameConnectedPlayer(player)) {
                player.sendMessage(Component.text(membershipConflictMessage(result.outcome()), NamedTextColor.RED));
            }
            return;
        }
        cacheCommittedMembership(player, result);
        if (!membershipResultMatches(result, null)) {
            if (sameConnectedPlayer(player)) {
                player.sendMessage(Component.text(
                        "That leave operation committed earlier, but your membership has changed since then.",
                        NamedTextColor.YELLOW
                ));
            }
            return;
        }
        if (sameConnectedPlayer(player)) {
            player.closeInventory();
            messages.send(player, "leave-success", Map.of(
                    "guild",
                    previousGuild == null ? previousState.guildId() : previousGuild.name()
            ));
        }
    }

    private void completeTrustedMembership(
            Player player,
            GuildDefinition joinedGuild,
            String successMessage,
            MembershipMutationResult result,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        UUID playerUuid = player.getUniqueId();
        membershipMutationGate.end(playerUuid);
        if (result == null || !result.committed() || result.playerState() == null) {
            try {
                reconcileMembershipState(player);
            } catch (RuntimeException ex) {
                logFailure("reconcile conflicted trusted Guild membership", ex);
            }
            String code = result != null
                    && result.outcome() == MembershipMutationResult.Outcome.OPERATION_ID_CONFLICT
                    ? "operation_id_conflict"
                    : "membership_conflict";
            String message = result == null
                    ? "Guild membership mutation returned no result."
                    : membershipConflictMessage(result.outcome());
            afterChanged.accept(TrustedResult.fail(code, message));
            return;
        }
        String expectedGuildId = joinedGuild == null ? null : joinedGuild.id();
        boolean matches = membershipResultMatches(result, expectedGuildId);
        try {
            cacheCommittedMembership(player, result);
            if (matches && joinedGuild != null && sameConnectedPlayer(player)) {
                announceGuildJoin(player, joinedGuild);
            }
        } catch (RuntimeException ex) {
            logFailure("publish committed trusted Guild membership", ex);
        }
        if (!matches) {
            afterChanged.accept(TrustedResult.fail(
                    "operation_superseded",
                    "The operation committed earlier, but the player's membership has changed since then."
            ));
            return;
        }
        afterChanged.accept(TrustedResult.ok("ok", successMessage, result.playerState()));
    }

    private void cacheCommittedMembership(Player player, MembershipMutationResult result) {
        PlayerGuildState state = result.playerState();
        UUID playerUuid = state.playerUuid();
        stateCache.put(playerUuid, state);
        assignmentCache.put(playerUuid, result.assignments());
        kitCooldownCache.put(playerUuid, new HashMap<>(result.kitCooldowns()));
        assignmentStreakCache.put(playerUuid, result.assignmentStreak());
        GuildDefinition guild = guild(state.guildId());
        if (guild != null && result.assignments().isEmpty()) {
            NoOpenAssignment.at(guild, state.level()).ifPresent(this::logNoOpenAssignment);
        }
        if (sameConnectedPlayer(player)) {
            updateGuildIdentityDisplay(player);
            refreshTaskScoreboard(player, false);
        }
    }

    private boolean membershipResultMatches(MembershipMutationResult result, String expectedGuildId) {
        PlayerGuildState state = result.playerState();
        if (expectedGuildId == null) {
            return !state.hasGuild();
        }
        return state.hasGuild() && state.guildId().equalsIgnoreCase(expectedGuildId);
    }

    private void failPlayerMembershipMutation(Player player, String operation, Throwable throwable) {
        membershipMutationGate.end(player.getUniqueId());
        reconcileMembershipState(player);
        if (sameConnectedPlayer(player)) {
            player.sendMessage(Component.text(
                    "Could not confirm that guild membership change. Please try again.",
                    NamedTextColor.RED
            ));
        }
        logFailure(operation, throwable);
    }

    private void failTrustedMembership(
            Player player,
            String operation,
            Throwable throwable,
            Consumer<TrustedResult<PlayerGuildState>> afterChanged
    ) {
        membershipMutationGate.end(player.getUniqueId());
        try {
            reconcileMembershipState(player);
        } catch (RuntimeException ex) {
            logFailure("reconcile failed trusted Guild membership", ex);
        }
        afterChanged.accept(TrustedResult.fail("storage_error", "Could not confirm guild membership change."));
        logFailure("trusted " + operation, throwable);
    }

    private void reconcileMembershipState(Player player) {
        if (hasConnectedReplacementPlayer(player)) {
            return;
        }
        boolean connected = sameConnectedPlayer(player);
        if (connected) {
            clearGuildIdentityDisplay(player);
        }
        forgetPlayerState(player.getUniqueId(), false);
        if (connected) {
            warmPlayer(player);
        }
    }

    private String membershipConflictMessage(MembershipMutationResult.Outcome outcome) {
        if (outcome == MembershipMutationResult.Outcome.OPERATION_ID_CONFLICT) {
            return "That membership operation ID was already used for a different request.";
        }
        return "Guild membership changed before this request committed. Please try again.";
    }

    private void sendMembershipMutationBusy(Player player) {
        player.sendMessage(Component.text("A guild membership change is already in progress.", NamedTextColor.YELLOW));
    }

    private void openMemberMenuIfOnline(Player player, GuildDefinition guild, List<ActiveAssignment> assignments) {
        if (sameConnectedPlayer(player)) {
            openMemberMenu(player, guild, assignments);
        }
    }

    /**
     * Gives a member the Assignment set that is due. When their guild has nothing to draw at their
     * Guild Level, nothing is stored and the player is told nothing: a set that has run out stays
     * until something can be drawn, and the operator reads why in the server log.
     *
     * @return false when a set is due and none can be drawn, so that the player has no current one
     */
    private boolean ensureAssignments(Player player, GuildDefinition guild, boolean notifyExpired) {
        UUID playerUuid = player.getUniqueId();
        List<ActiveAssignment> assignments = assignmentCache.getOrDefault(playerUuid, List.of());
        if (!GuildRules.needsNewAssignments(assignments, now())) {
            return true;
        }
        PlayerGuildState state = stateCache.get(playerUuid);
        Optional<NoOpenAssignment> nothing = state == null ? Optional.empty() : NoOpenAssignment.at(guild, state.level());
        if (nothing.isPresent()) {
            logNoOpenAssignment(nothing.get());
            return false;
        }
        boolean expired = !assignments.isEmpty();
        issueAssignments(playerUuid, issued -> sendAssignmentNotice(
                player,
                expired && notifyExpired ? "assignment-expired" : "assignment-issued",
                issued
        ));
        return true;
    }

    /** Tells the operator that members of a guild get no Assignments, once until the configuration is loaded again. */
    private void logNoOpenAssignment(NoOpenAssignment nothing) {
        if (loggedNoOpenAssignments.add(nothing) && plugin != null) {
            plugin.getLogger().warning(nothing.warning());
        }
    }

    private void refreshTaskScoreboard(Player player, boolean ensureCurrentAssignments) {
        if (taskScoreboards == null || catalog == null || !sameConnectedPlayer(player)) {
            return;
        }
        UUID playerUuid = player.getUniqueId();
        if (!taskScoreboardPreference(playerUuid)) {
            taskScoreboards.clearPlayer(player);
            return;
        }
        PlayerGuildState state = stateCache.get(playerUuid);
        List<ActiveAssignment> assignments = assignmentCache.get(playerUuid);
        if (state == null || assignments == null) {
            warmPlayer(player);
            taskScoreboards.clearPlayer(player);
            return;
        }
        if (!state.hasGuild()) {
            taskScoreboards.clearPlayer(player);
            return;
        }
        GuildDefinition guild = catalog.guild(state.guildId()).orElse(null);
        if (guild == null) {
            taskScoreboards.clearPlayer(player);
            return;
        }
        if (ensureCurrentAssignments) {
            ensureAssignments(player, guild, true);
            assignments = assignmentCache.getOrDefault(playerUuid, List.of());
        }
        if (!hasActiveAssignments(assignments)) {
            taskScoreboards.clearPlayer(player);
            return;
        }
        taskScoreboards.updatePlayer(player, guild, state, assignments);
    }

    private boolean hasActiveAssignments(List<ActiveAssignment> assignments) {
        Instant now = now();
        return assignments.stream()
                .anyMatch(assignment -> AssignmentStatus.of(assignment, now).active());
    }

    private void applyTaskScoreboardPreference(Player player, boolean enabled) {
        applyTaskScoreboardPreference(player, enabled, () -> {
        }, ignored -> {
        });
    }

    private void applyTaskScoreboardPreference(
            Player player,
            boolean enabled,
            Runnable afterCommitted,
            Consumer<TrustedResult<Void>> completion
    ) {
        UUID playerUuid = player.getUniqueId();
        submitPreferenceMutation(
                player,
                "update task scoreboard preference",
                repo -> repo.setTaskScoreboardPreference(playerUuid, enabled, now()),
                () -> {
                    taskScoreboardPreferenceCache.put(playerUuid, enabled);
                    if (enabled) {
                        refreshTaskScoreboard(player, true);
                    } else if (taskScoreboards != null) {
                        taskScoreboards.clearPlayer(player);
                    }
                    messages.send(player, "task-scoreboard-toggle", Map.of(
                            "state", scoreboardState(enabled)));
                    afterCommitted.run();
                },
                completion
        );
    }

    private void applyGuildPrefixPreference(Player player, boolean enabled) {
        applyGuildPrefixPreference(player, enabled, () -> {
        }, ignored -> {
        });
    }

    private void applyGuildPrefixPreference(
            Player player,
            boolean enabled,
            Runnable afterCommitted,
            Consumer<TrustedResult<Void>> completion
    ) {
        UUID playerUuid = player.getUniqueId();
        submitPreferenceMutation(
                player,
                "update guild prefix preference",
                repo -> repo.setGuildPrefixPreference(playerUuid, enabled, now()),
                () -> {
                    guildPrefixPreferenceCache.put(playerUuid, enabled);
                    updateGuildIdentityDisplay(player);
                    player.sendMessage(Component.text(
                            "Guild chat and tab prefix is now " + prefixState(enabled) + ".",
                            NamedTextColor.GREEN
                    ));
                    afterCommitted.run();
                },
                completion
        );
    }

    private void applyPassivePerkPreference(Player player, String guildId, String perkKey, boolean enabled) {
        applyPassivePerkPreference(player, guildId, perkKey, enabled, () -> {
        }, ignored -> {
        });
    }

    private void applyPassivePerkPreference(
            Player player,
            String guildId,
            String perkKey,
            boolean enabled,
            Runnable afterCommitted,
            Consumer<TrustedResult<Void>> completion
    ) {
        UUID playerUuid = player.getUniqueId();
        submitPreferenceMutation(
                player,
                "update passive perk preference",
                repo -> repo.setPassivePerkPreference(
                        playerUuid, guildId, perkKey, enabled, now()),
                () -> {
                    passivePerkPreferenceCache
                            .computeIfAbsent(playerUuid, ignored -> new HashMap<>())
                            .put(passivePerkPreferenceKey(guildId, perkKey), enabled);
                    afterCommitted.run();
                },
                completion
        );
    }

    private void submitPreferenceMutation(
            Player player,
            String operation,
            Consumer<GuildRepository> storageMutation,
            Runnable publishCommitted,
            Consumer<TrustedResult<Void>> completion
    ) {
        UUID playerUuid = player.getUniqueId();
        if (!preferenceMutationInProgress.add(playerUuid)) {
            player.sendMessage(Component.text(
                    "Another preference update is still being confirmed.",
                    NamedTextColor.YELLOW
            ));
            completion.accept(TrustedResult.fail(
                    "mutation_in_progress", "Another preference update is still being confirmed."));
            return;
        }
        CompletableFuture<Void> future = runStorage(storageMutation);
        future.whenComplete((ignored, throwable) -> runMain(() -> {
            preferenceMutationInProgress.remove(playerUuid);
            if (throwable != null) {
                logFailure(operation, throwable);
                if (sameConnectedPlayer(player)) {
                    player.sendMessage(Component.text(
                            "Could not save that preference. Nothing changed.",
                            NamedTextColor.RED
                    ));
                }
                completion.accept(TrustedResult.fail(
                        "storage_error", "Could not save that preference."));
                return;
            }
            try {
                publishCommitted.run();
            } catch (RuntimeException ex) {
                logFailure("publish committed preference", ex);
            }
            completion.accept(TrustedResult.ok(
                    "ok", "Updated guild preference.", null));
        }));
    }

    public boolean passivePerkEnabled(Player player, String guildId, String perkKey) {
        return passivePerkPreference(player.getUniqueId(), guildId, perkKey);
    }

    public boolean passivePerkEnabled(Player player, String perkKey) {
        PlayerGuildState state = cachedState(player);
        if (state == null || !state.hasGuild()) {
            return false;
        }
        return passivePerkEnabled(player, state.guildId(), perkKey);
    }

    private boolean taskScoreboardPreference(UUID playerUuid) {
        if (catalog == null) {
            return true;
        }
        return taskScoreboardPreferenceCache.getOrDefault(playerUuid, catalog.taskScoreboardDefaultEnabled());
    }

    private boolean guildPrefixPreference(UUID playerUuid) {
        return guildPrefixPreferenceCache.getOrDefault(playerUuid, false);
    }

    private boolean passivePerksPreference(UUID playerUuid) {
        return passivePerksPreferenceCache.getOrDefault(playerUuid, true);
    }

    private boolean passivePerkPreference(UUID playerUuid, String guildId, String perkKey) {
        Map<String, Boolean> preferences = passivePerkPreferenceCache.get(playerUuid);
        if (preferences != null) {
            Boolean enabled = preferences.get(passivePerkPreferenceKey(guildId, perkKey));
            if (enabled != null) {
                return enabled;
            }
        }
        return passivePerksPreference(playerUuid);
    }

    private String scoreboardState(boolean enabled) {
        return enabled ? "enabled" : "hidden";
    }

    private String prefixState(boolean enabled) {
        return enabled ? "enabled" : "hidden";
    }

    private String passivePerkState(boolean enabled) {
        return enabled ? "enabled" : "disabled";
    }

    private void sendAssignmentNotice(Player player, String messageKey, List<ActiveAssignment> assignments) {
        if (!sameConnectedPlayer(player)) {
            return;
        }
        messages.send(player, messageKey);
        sendAssignments(player, assignments);
    }

    private void sendAssignments(Player player, List<ActiveAssignment> assignments) {
        Instant now = now();
        player.sendMessage(Component.text("Guild assignments:", NamedTextColor.GOLD));
        for (ActiveAssignment assignment : assignments) {
            AssignmentStatus state = AssignmentStatus.of(assignment, now);
            String status = state.active() ? assignment.progress() + "/" + assignment.goal() : state.label();
            String time = assignment.expired(now) ? "expired" : TimeFormatter.concise(Duration.between(now, assignment.expiresAt()));
            player.sendMessage(Component.text("- " + assignment.description() + " [" + status + "] " + time, NamedTextColor.WHITE));
        }
    }

    private void issueAssignments(UUID playerUuid, Consumer<List<ActiveAssignment>> afterIssued) {
        if (!assignmentRefreshInProgress.add(playerUuid)) {
            return;
        }
        beginAssignmentSetMutation(playerUuid, AssignmentSetChange.REPLACE, result -> {
            assignmentRefreshInProgress.remove(playerUuid);
            if (!result.success()) {
                if (plugin != null) {
                    plugin.getLogger().warning(
                            "Could not issue Assignments for " + playerUuid + ": " + result.message());
                }
                return;
            }
            afterIssued.accept(result.value());
        });
    }

    private GuildAssignmentSnapshot apiAssignmentSnapshot(ActiveAssignment assignment) {
        return new GuildAssignmentSnapshot(
                assignment.id(),
                assignment.taskId(),
                assignment.type(),
                assignment.description(),
                assignment.goal(),
                assignment.progress(),
                assignment.xp(),
                assignment.materials(),
                assignment.entities(),
                assignment.biomes(),
                assignment.enchantments(),
                assignment.potions(),
                assignment.issuedAt(),
                assignment.expiresAt(),
                assignment.complete(),
                assignment.turnedIn()
        );
    }

    private void withPlayerMutationData(Player player, Consumer<PlayerData> action) {
        withPlayerMutationData(player, action, ignored -> {
        });
    }

    private void withPlayerMutationData(
            Player player,
            Consumer<PlayerData> action,
            Consumer<TrustedResult<Void>> failure
    ) {
        if (provisionalKitPackageUnpackOperations.containsKey(player.getUniqueId())) {
            if (sameConnectedPlayer(player)) {
                player.sendMessage(Component.text(
                        "Reconnect before another guild action so your Kit-package receipt can settle.",
                        NamedTextColor.YELLOW
                ));
            }
            failure.accept(TrustedResult.fail(
                    "reconnect_required",
                    "Reconnect before another guild mutation so the Kit-package receipt can settle."
            ));
            return;
        }
        withPlayerData(player, action, failure);
    }

    private void withPlayerData(Player player, Consumer<PlayerData> action) {
        withPlayerData(player, action, ignored -> {
        });
    }

    private void withPlayerData(
            Player player,
            Consumer<PlayerData> action,
            Consumer<TrustedResult<Void>> failure
    ) {
        UUID playerUuid = player.getUniqueId();
        Player currentPlayer = plugin == null ? null : Bukkit.getPlayer(playerUuid);
        if (!PlayerSessionBinding.mayAccessPlayerData(
                plugin != null,
                player,
                currentPlayer,
                Player::isConnected
        )) {
            failure.accept(TrustedResult.fail(
                    "player_disconnected",
                    "Player session changed before the guild request could start."
            ));
            return;
        }
        PlayerRecovery paused = pausedRecovery(playerUuid);
        if (paused != null) {
            player.sendMessage(Component.text(paused.pausedNotice(), NamedTextColor.RED));
            failure.accept(TrustedResult.fail("recovery_required", paused.reviewReason()));
            return;
        }
        if (playerDataLoaded(playerUuid)) {
            if (membershipMutationGate.isActive(playerUuid) || hydrationGate.isActive(playerUuid)) {
                player.sendMessage(Component.text(
                        "Another guild change is still being confirmed. Please wait a moment.",
                        NamedTextColor.YELLOW
                ));
                failure.accept(TrustedResult.fail(
                        "mutation_in_progress", "Another guild change is still being confirmed."));
                return;
            }
            PlayerRecovery mismatch = markerMismatch(player);
            if (mismatch != null) {
                pauseMismatchedRecovery(player, mismatch);
                failure.accept(TrustedResult.fail("recovery_required", mismatch.reviewReason()));
                return;
            }
            action.accept(new PlayerData(
                    stateCache.get(playerUuid),
                    assignmentCache.get(playerUuid),
                    kitCooldownCache.get(playerUuid),
                    assignmentStreakCache.get(playerUuid),
                    taskScoreboardPreferenceCache.get(playerUuid),
                    guildPrefixPreferenceCache.get(playerUuid),
                    passivePerksPreferenceCache.get(playerUuid),
                    passivePerkPreferenceCache.getOrDefault(playerUuid, Map.of())
            ));
            return;
        }
        hydrationWaiters.computeIfAbsent(playerUuid, ignored -> new ArrayList<>())
                .add(new PlayerDataWaiter(player, action, failure));
        warmPlayer(player);
    }

    /**
     * How a player stands in the running plugin. It only looks: no message, no data load, no recovery
     * and no new Assignment set starts because of it. Server thread.
     *
     * @param playerUuid any player, online or not
     * @return an immutable snapshot
     */
    public PlayerStanding standing(UUID playerUuid) {
        Player player = plugin == null ? null : Bukkit.getPlayer(playerUuid);
        boolean online = player != null && player.isConnected();
        boolean loaded = playerDataLoaded(playerUuid);
        return new PlayerStanding(
                playerUuid,
                online,
                loaded ? stateCache.get(playerUuid) : null,
                loaded ? assignmentCache.get(playerUuid) : List.of(),
                loaded ? assignmentStreakCache.get(playerUuid) : null,
                loaded ? kitCooldownCache.get(playerUuid) : Map.of(),
                pausedRecovery(playerUuid),
                online && loaded ? markerMismatch(player) : null,
                provisionalKitPackageUnpackOperations.containsKey(playerUuid),
                hydrationGate.isActive(playerUuid) || pendingAssignmentProgressRecoveries.containsKey(playerUuid),
                membershipMutationGate.isActive(playerUuid) || assignmentRefreshInProgress.contains(playerUuid),
                taskScoreboardPreference(playerUuid)
        );
    }

    /** Whether everything a guild action reads about the player is in memory and belongs to this login. */
    private boolean playerDataLoaded(UUID playerUuid) {
        return !freshJoinHydrationRequirement.freshJoinRequired(playerUuid)
                && stateCache.get(playerUuid) != null
                && assignmentCache.get(playerUuid) != null
                && kitCooldownCache.get(playerUuid) != null
                && assignmentStreakCache.get(playerUuid) != null;
    }

    /** The recovery that is paused for an administrator and stops the player's guild actions, or null. */
    private PlayerRecovery pausedRecovery(UUID playerUuid) {
        if (paidMembershipQuarantined.contains(playerUuid)) {
            return PlayerRecovery.PAID_MEMBERSHIP;
        }
        if (assignmentTurnInQuarantined.contains(playerUuid)) {
            return PlayerRecovery.ASSIGNMENT_DELIVERY;
        }
        if (atomicBenefitQuarantined.contains(playerUuid)) {
            return PlayerRecovery.KIT_BOOST_OR_SHOP;
        }
        return kitPackageUnpackQuarantined.contains(playerUuid) ? PlayerRecovery.KIT_PACKAGE : null;
    }

    /**
     * The first recovery whose marker on the player does not match what this session recorded, or null.
     * Reads the player's persistent data and changes nothing; {@link #pauseMismatchedRecovery} acts on it.
     */
    private PlayerRecovery markerMismatch(Player player) {
        UUID playerUuid = player.getUniqueId();
        PaidMembershipMarker marker = paidMembershipMarker(player);
        UUID provisionalOperation = provisionalPaidMembershipOperations.get(playerUuid);
        if (marker.malformed()
                || marker.present() && !marker.operationId().equals(provisionalOperation)
                || !marker.present() && provisionalOperation != null) {
            return PlayerRecovery.PAID_MEMBERSHIP;
        }
        AssignmentTurnInMarker assignmentMarker = assignmentTurnInMarker(player);
        if (assignmentMarker.malformed()
                || !assignmentMarker.operationIds().equals(
                        provisionalAssignmentTurnInOperations.getOrDefault(playerUuid, Set.of()))) {
            return PlayerRecovery.ASSIGNMENT_DELIVERY;
        }
        AtomicBenefitMarker atomicMarker = atomicBenefitMarker(player);
        if (atomicMarker.malformed()
                || atomicMarker.sequenceOrZero() != verifiedAtomicBenefitWatermarks.getOrDefault(playerUuid, 0L)) {
            return PlayerRecovery.KIT_BOOST_OR_SHOP;
        }
        KitPackageUnpackMarker packageMarker = kitPackageUnpackMarker(player);
        UUID provisionalPackage = provisionalKitPackageUnpackOperations.get(playerUuid);
        if (packageMarker.malformed()
                || packageMarker.present() && !packageMarker.operationId().equals(provisionalPackage)
                || !packageMarker.present() && provisionalPackage != null) {
            return PlayerRecovery.KIT_PACKAGE;
        }
        return null;
    }

    private void pauseMismatchedRecovery(Player player, PlayerRecovery recovery) {
        switch (recovery) {
            case PAID_MEMBERSHIP -> quarantinePaidMembership(
                    player, "cached player state does not match paid-membership recovery", null);
            case ASSIGNMENT_DELIVERY -> quarantineAssignmentTurnIn(
                    player, "cached player state does not match assignment turn-in recovery", null);
            case KIT_BOOST_OR_SHOP -> quarantineAtomicBenefit(
                    player, "cached player state does not match atomic benefit recovery", null);
            case KIT_PACKAGE -> quarantineKitPackageUnpack(
                    player, "cached player state does not match Kit-package recovery", null);
        }
    }

    private void loadPlayerData(UUID playerUuid, String playerName, Consumer<PlayerData> success, Runnable failure) {
        onMain(supplyStorage(repo -> {
            PlayerGuildState state = repo.getOrCreatePlayer(playerUuid, playerName, now());
            List<ActiveAssignment> assignments = state.hasGuild() ? repo.assignments(playerUuid) : List.of();
            Map<String, Instant> kitCooldowns = state.hasGuild() ? repo.kitCooldowns(playerUuid, state.guildId()) : Map.of();
            AssignmentStreak assignmentStreak = state.hasGuild()
                    ? repo.assignmentStreak(playerUuid, state.guildId(), now())
                    : AssignmentStreak.empty(playerUuid, "", now());
            Boolean taskScoreboardPreference = repo.taskScoreboardPreference(playerUuid);
            Boolean guildPrefixPreference = repo.guildPrefixPreference(playerUuid);
            Boolean passivePerksPreference = repo.passivePerksPreference(playerUuid);
            Map<String, Boolean> passivePerkPreferences = repo.passivePerkPreferences(playerUuid);
            return new PlayerData(
                    state,
                    assignments,
                    kitCooldowns,
                    assignmentStreak,
                    taskScoreboardPreference,
                    guildPrefixPreference,
                    passivePerksPreference,
                    passivePerkPreferences
            );
        }), "load player guild data", success, failure);
    }

    private void cacheData(PlayerData data) {
        stateCache.put(data.state().playerUuid(), data.state());
        assignmentCache.put(data.state().playerUuid(), List.copyOf(data.assignments()));
        kitCooldownCache.put(data.state().playerUuid(), new HashMap<>(data.kitCooldowns()));
        assignmentStreakCache.put(data.state().playerUuid(), data.assignmentStreak());
        if (data.taskScoreboardPreference() == null) {
            taskScoreboardPreferenceCache.remove(data.state().playerUuid());
        } else {
            taskScoreboardPreferenceCache.put(data.state().playerUuid(), data.taskScoreboardPreference());
        }
        if (data.guildPrefixPreference() == null) {
            guildPrefixPreferenceCache.remove(data.state().playerUuid());
        } else {
            guildPrefixPreferenceCache.put(data.state().playerUuid(), data.guildPrefixPreference());
        }
        if (data.passivePerksPreference() == null) {
            passivePerksPreferenceCache.remove(data.state().playerUuid());
        } else {
            passivePerksPreferenceCache.put(data.state().playerUuid(), data.passivePerksPreference());
        }
        passivePerkPreferenceCache.put(data.state().playerUuid(), new HashMap<>(data.passivePerkPreferences()));
    }

    private void cacheProgress(Player player, PlayerGuildState state, int xp, int level, Instant updatedAt) {
        cacheProgress(player, state, xp, level, updatedAt, false);
    }

    private void cacheProgress(Player player, PlayerGuildState state, int xp, int level, Instant updatedAt, boolean announceLevelUp) {
        int newLevel = Math.max(1, level);
        stateCache.put(player.getUniqueId(), new PlayerGuildState(
                player.getUniqueId(),
                player.getName(),
                state.guildId(),
                Math.max(0, xp),
                newLevel,
                state.joinedAt(),
                updatedAt,
                state.lastSwitchAt()
        ));
        updateGuildIdentityDisplay(player);
        if (announceLevelUp && catalog != null && state.hasGuild() && newLevel > state.level()) {
            catalog.guild(state.guildId()).ifPresent(guild -> announceGuildLevelUp(player, guild, newLevel));
        }
    }

    private void announceGuildLevelUp(Player player, GuildDefinition guild, int newLevel) {
        Bukkit.broadcast(Component.text(player.getName(), NamedTextColor.GOLD)
                .append(Component.text(" reached ", NamedTextColor.YELLOW))
                .append(Component.text(guildRank(guild, newLevel), NamedTextColor.AQUA))
                .append(Component.text(" in the ", NamedTextColor.YELLOW))
                .append(Component.text(guild.name() + " Guild", NamedTextColor.AQUA))
                .append(Component.text("!", NamedTextColor.YELLOW)));
        playGuildLevelUpEffects(player);
    }

    private void announceGuildJoin(Player player, GuildDefinition guild) {
        Bukkit.broadcast(Component.text(player.getName(), NamedTextColor.GOLD)
                .append(Component.text(" joined the ", NamedTextColor.YELLOW))
                .append(Component.text(guild.name() + " Guild", NamedTextColor.AQUA))
                .append(Component.text("!", NamedTextColor.YELLOW)));
        playGuildJoinEffects(player);
    }

    private void playGuildJoinEffects(Player player) {
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9F, 1.15F);
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8F, 1.1F);
        player.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, player.getLocation().add(0D, 1.1D, 0D), 32, 0.55D, 0.65D, 0.55D, 0.04D);
        player.getWorld().spawnParticle(Particle.END_ROD, player.getLocation().add(0D, 1.0D, 0D), 20, 0.5D, 0.55D, 0.5D, 0.025D);
    }

    private void playGuildLevelUpEffects(Player player) {
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0F, 1.0F);
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0F, 0.9F);
        player.playSound(player.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_TWINKLE, 0.9F, 1.2F);
        player.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, player.getLocation().add(0D, 1.1D, 0D), 48, 0.65D, 0.8D, 0.65D, 0.05D);
        player.getWorld().spawnParticle(Particle.FIREWORK, player.getLocation().add(0D, 1.4D, 0D), 32, 0.75D, 0.8D, 0.75D, 0.04D);
        player.getWorld().spawnParticle(Particle.END_ROD, player.getLocation().add(0D, 1.0D, 0D), 24, 0.55D, 0.7D, 0.55D, 0.03D);
    }

    private List<PlayerGuildState> recalculateStoredLevels(
            GuildRepository repo,
            GuildCatalog currentCatalog,
            Instant recalculatedAt
    ) {
        if (currentCatalog == null) {
            return List.of();
        }
        Map<String, Map<Integer, Integer>> thresholds = new LinkedHashMap<>();
        currentCatalog.allGuilds().forEach(guild ->
                thresholds.put(guild.id(), guild.levelThresholds()));
        return repo.recalculateGuildLevels(thresholds, recalculatedAt);
    }

    private void publishRecalculatedLevels(List<PlayerGuildState> changed) {
        for (PlayerGuildState committed : changed) {
            stateCache.computeIfPresent(committed.playerUuid(), (playerUuid, cached) ->
                    cached.updatedAt().isAfter(committed.updatedAt()) ? cached : committed);
            if (plugin == null) {
                continue;
            }
            Player online = Bukkit.getPlayer(committed.playerUuid());
            if (online != null && online.isOnline()) {
                updateGuildIdentityDisplay(online);
                refreshTaskScoreboard(online, false);
            }
        }
    }

    private PotionType potionType(ItemStack item) {
        if (!isPotionMaterial(item.getType()) || !(item.getItemMeta() instanceof PotionMeta potionMeta)) {
            return null;
        }
        return potionMeta.hasBasePotionType() ? potionMeta.getBasePotionType() : null;
    }

    private static boolean isPotionMaterial(Material material) {
        return material == Material.POTION
                || material == Material.SPLASH_POTION
                || material == Material.LINGERING_POTION;
    }

    private boolean hasSpace(Player player, GuildDefinition guild, KitDefinition kit) {
        List<ItemStack> simulated = new ArrayList<>();
        for (ItemStack content : player.getInventory().getStorageContents()) {
            simulated.add(content == null ? null : content.clone());
        }
        for (KitItemDefinition item : kit.items()) {
            for (ItemStack stack : kitItemSpaceStacks(item)) {
                if (!placeInSimulatedInventory(simulated, stack)) {
                    return false;
                }
            }
        }
        return true;
    }

    private List<ItemStack> kitItemSpaceStacks(KitItemDefinition item) {
        if (item.lootTable() != null) {
            List<ItemStack> stacks = new ArrayList<>();
            for (int roll = 0; roll < item.amount(); roll++) {
                stacks.add(spacePlaceholder("loot-" + roll));
            }
            return stacks;
        }
        if (!item.randomMaterials().isEmpty()) {
            int slots = item.randomMaterials().stream()
                    .mapToInt(material -> slotsNeeded(item.amount(), material))
                    .max()
                    .orElse(1);
            List<ItemStack> stacks = new ArrayList<>();
            for (int slot = 0; slot < slots; slot++) {
                stacks.add(spacePlaceholder("random-" + slot));
            }
            return stacks;
        }
        return List.of(new ItemStack(item.material(), item.amount()));
    }

    private int slotsNeeded(int amount, Material material) {
        int maxStackSize = Math.max(1, material.getMaxStackSize());
        return Math.max(1, (amount + maxStackSize - 1) / maxStackSize);
    }

    private ItemStack spacePlaceholder(String key) {
        ItemStack stack = new ItemStack(Material.BOW, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text("kit space " + key));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private boolean placeInSimulatedInventory(List<ItemStack> simulated, Material material, int amount) {
        return placeInSimulatedInventory(simulated, new ItemStack(material, amount));
    }

    private boolean placeInSimulatedInventory(List<ItemStack> simulated, ItemStack item) {
        int remaining = item.getAmount();
        for (int i = 0; i < simulated.size() && remaining > 0; i++) {
            ItemStack stack = simulated.get(i);
            if (stack == null || stack.getType().isAir()) {
                int placed = Math.min(remaining, item.getMaxStackSize());
                ItemStack placedItem = item.clone();
                placedItem.setAmount(placed);
                simulated.set(i, placedItem);
                remaining -= placed;
                continue;
            }
            if (stack.isSimilar(item) && stack.getAmount() < stack.getMaxStackSize()) {
                int placed = Math.min(remaining, stack.getMaxStackSize() - stack.getAmount());
                stack.setAmount(stack.getAmount() + placed);
                remaining -= placed;
            }
        }
        return remaining <= 0;
    }

    private CompletableFuture<Void> runStorage(Consumer<GuildRepository> action) {
        return storageCoordinator.runStorage(action);
    }

    private <T> CompletableFuture<T> supplyStorage(Function<GuildRepository, T> action) {
        return storageCoordinator.supplyStorage(action);
    }

    private <T> void onMain(CompletableFuture<T> future, String operation, Consumer<T> success) {
        storageCoordinator.onMain(future, operation, success);
    }

    private <T> void onMain(CompletableFuture<T> future, String operation, Consumer<T> success, Runnable failure) {
        storageCoordinator.onMain(future, operation, success, failure);
    }

    private <T, R> void onMainTrusted(
            CompletableFuture<T> future,
            String operation,
            Consumer<T> success,
            Consumer<TrustedResult<R>> failure
    ) {
        storageCoordinator.onMainTrusted(future, operation, success, failure);
    }

    private void runMain(Runnable action) {
        storageCoordinator.runMain(action);
    }

    /** The server-thread path shared by this service's API and listeners. */
    public MainThreadHandoff mainThreadHandoff() {
        return mainThread;
    }

    private boolean asyncMode() {
        return storageCoordinator.asyncMode();
    }

    private void logFailure(String operation, Throwable throwable) {
        storageCoordinator.logFailure(operation, throwable);
    }

    Instant now() {
        return Instant.now(clock);
    }

    private record PlayerData(
            PlayerGuildState state,
            List<ActiveAssignment> assignments,
            Map<String, Instant> kitCooldowns,
            AssignmentStreak assignmentStreak,
            Boolean taskScoreboardPreference,
            Boolean guildPrefixPreference,
            Boolean passivePerksPreference,
            Map<String, Boolean> passivePerkPreferences
    ) {
        private PlayerData {
            assignments = List.copyOf(assignments);
            kitCooldowns = Map.copyOf(kitCooldowns);
            passivePerkPreferences = Map.copyOf(passivePerkPreferences);
        }
    }

    private record PlayerDataWaiter(
            Player player,
            Consumer<PlayerData> success,
            Consumer<TrustedResult<Void>> failure
    ) {
    }

    private record PaidMembershipMarker(boolean present, boolean malformed, UUID operationId) {
        private static PaidMembershipMarker absent() {
            return new PaidMembershipMarker(false, false, null);
        }

        private static PaidMembershipMarker present(UUID operationId) {
            return new PaidMembershipMarker(true, false, operationId);
        }

        private static PaidMembershipMarker malformedValue() {
            return new PaidMembershipMarker(true, true, null);
        }
    }

    private record AssignmentTurnInMarker(
            boolean present,
            boolean malformed,
            Set<UUID> operationIds
    ) {
        private AssignmentTurnInMarker {
            operationIds = operationIds == null ? Set.of() : Set.copyOf(operationIds);
        }

        private static AssignmentTurnInMarker absent() {
            return new AssignmentTurnInMarker(false, false, Set.of());
        }

        private static AssignmentTurnInMarker present(List<UUID> operationIds) {
            return new AssignmentTurnInMarker(true, false, new LinkedHashSet<>(operationIds));
        }

        private static AssignmentTurnInMarker malformedValue() {
            return new AssignmentTurnInMarker(true, true, Set.of());
        }
    }

    private record AtomicBenefitMarker(boolean present, boolean malformed, long sequence) {
        private static AtomicBenefitMarker absent() {
            return new AtomicBenefitMarker(false, false, 0L);
        }

        private static AtomicBenefitMarker present(long sequence) {
            return new AtomicBenefitMarker(true, false, sequence);
        }

        private static AtomicBenefitMarker malformedValue() {
            return new AtomicBenefitMarker(true, true, 0L);
        }

        private long sequenceOrZero() {
            return present && !malformed ? sequence : 0L;
        }
    }

    private record KitPackageUnpackMarker(
            boolean present,
            boolean malformed,
            UUID operationId
    ) {
        private static KitPackageUnpackMarker absent() {
            return new KitPackageUnpackMarker(false, false, null);
        }

        private static KitPackageUnpackMarker present(UUID operationId) {
            return new KitPackageUnpackMarker(
                    true, false, Objects.requireNonNull(operationId, "operationId"));
        }

        private static KitPackageUnpackMarker malformedValue() {
            return new KitPackageUnpackMarker(true, true, null);
        }
    }

    private record KitPackageUnpackRecoveryLookup(
            KitPackageUnpackReceipt markerReceipt,
            KitPackageUnpackReceipt activeReceipt
    ) {
    }

    private record KitPackageUnpackSnapshots(ItemStack[] original, ItemStack[] planned) {
        private KitPackageUnpackSnapshots {
            original = cloneItemStackArray(original);
            planned = cloneItemStackArray(planned);
            if (original.length == 0 || original.length != planned.length) {
                throw new IllegalArgumentException(
                        "Kit-package snapshots must have one equal non-empty size");
            }
        }

        @Override
        public ItemStack[] original() {
            return cloneItemStackArray(original);
        }

        @Override
        public ItemStack[] planned() {
            return cloneItemStackArray(planned);
        }

        private static ItemStack[] cloneItemStackArray(ItemStack[] contents) {
            Objects.requireNonNull(contents, "contents");
            ItemStack[] copy = new ItemStack[contents.length];
            for (int slot = 0; slot < contents.length; slot++) {
                copy[slot] = contents[slot] == null ? null : contents[slot].clone();
            }
            return copy;
        }
    }

    private record AtomicBenefitRecoveryLookup(
            List<AtomicBenefitReceipt> receipts,
            long persistedWatermark
    ) {
        private AtomicBenefitRecoveryLookup {
            receipts = receipts == null ? List.of() : List.copyOf(receipts);
            if (persistedWatermark < 0L) {
                throw new IllegalArgumentException("persistedWatermark cannot be negative");
            }
        }
    }

    private record PendingAssignmentProgressRecovery(
            AssignmentProgressMutation mutation,
            AssignmentProgressBuffer.Progress progress
    ) {
        private PendingAssignmentProgressRecovery {
            Objects.requireNonNull(mutation, "mutation");
            Objects.requireNonNull(progress, "progress");
        }
    }

    private record AssignmentTurnInRecoveryLookup(
            List<AssignmentTurnInReceipt> receipts,
            Set<UUID> markerOperationIds
    ) {
        private AssignmentTurnInRecoveryLookup {
            receipts = receipts == null ? List.of() : List.copyOf(receipts);
            markerOperationIds = markerOperationIds == null ? Set.of() : Set.copyOf(markerOperationIds);
        }
    }

    private record PaidMembershipRecoveryLookup(
            PaidMembershipReceipt markerReceipt,
            PaidMembershipReceipt unsettledReceipt
    ) {
    }

    private record PaidMembershipReceiptMatch(boolean valid, PaidMembershipReceipt receipt) {
        private static PaidMembershipReceiptMatch valid(PaidMembershipReceipt receipt) {
            return new PaidMembershipReceiptMatch(true, receipt);
        }

        private static PaidMembershipReceiptMatch invalid() {
            return new PaidMembershipReceiptMatch(false, null);
        }
    }

    /** What is done to a player's Assignment set. */
    private enum AssignmentSetChange {
        /** A newly drawn set takes its place. With nothing to draw that is refused, and the old set stays. */
        REPLACE,
        /** It is deleted. */
        CLEAR
    }

    private record ShopStock(Map<Material, Integer> materials, List<PotionStockEntry> potions) {
        private ShopStock {
            materials = Map.copyOf(materials);
            potions = List.copyOf(potions);
        }
    }

    private record GuildWorksData(
            Map<String, Map<Material, Integer>> donations,
            List<GuildWorkPlacement> placements
    ) {
        private GuildWorksData {
            Map<String, Map<Material, Integer>> copied = new LinkedHashMap<>();
            donations.forEach((workId, materials) -> copied.put(workId, Map.copyOf(materials)));
            donations = Map.copyOf(copied);
            placements = List.copyOf(placements);
        }
    }

    private record GuildWorkClickData(Map<Material, Integer> donations, GuildWorkPlacement placement) {
        private GuildWorkClickData {
            donations = Map.copyOf(donations);
        }
    }

    private record PlacementValidation(boolean valid, String message) {
    }

    private record GuildWorkPlacementSession(
            String guildId,
            String workId,
            Location anchor,
            GuildWorkSchematicPreview preview,
            int rotation,
            List<Location> previewLocations,
            Location origin,
            long lastPreviewTick
    ) {
        private GuildWorkPlacementSession {
            rotation = Math.floorMod(rotation, 360);
            previewLocations = List.copyOf(previewLocations);
        }

        private GuildWorkPlacementSession withRotation(int nextRotation) {
            return new GuildWorkPlacementSession(
                    guildId,
                    workId,
                    anchor,
                    preview,
                    nextRotation,
                    previewLocations,
                    origin,
                    lastPreviewTick
            );
        }

        private GuildWorkPlacementSession withPreview(Location nextOrigin, List<Location> nextPreviewLocations, long tick) {
            return new GuildWorkPlacementSession(
                    guildId,
                    workId,
                    anchor,
                    preview,
                    rotation,
                    nextPreviewLocations,
                    nextOrigin,
                    tick
            );
        }

        private GuildWorkDefinition work(GuildCatalog catalog) {
            if (catalog == null) {
                return null;
            }
            GuildDefinition guild = catalog.guild(guildId).orElse(null);
            if (guild == null) {
                return null;
            }
            return guild.works().stream()
                    .filter(work -> work.id().equals(workId))
                    .findFirst()
                    .orElse(null);
        }
    }

    public record TrustedShopStock(Map<Material, Integer> materials, List<PotionStockEntry> potions) {
        public TrustedShopStock {
            materials = Map.copyOf(materials);
            potions = List.copyOf(potions);
        }
    }

    @FunctionalInterface
    public interface MembershipMutationPreflight {
        boolean allow(PlayerGuildState currentState, String targetGuildId);
    }

    @FunctionalInterface
    public interface GuildXpMutationPreflight {
        boolean allow(PlayerGuildState currentState, int newXp, int newLevel);
    }

    @FunctionalInterface
    public interface AssignmentProgressMutationPreflight {
        boolean allow(PlayerGuildState currentState, List<ActiveAssignment> assignments);
    }

    public record TrustedResult<T>(boolean success, String code, String message, T value) {
        public static <T> TrustedResult<T> ok(String code, String message, T value) {
            return new TrustedResult<>(true, code, message, value);
        }

        public static <T> TrustedResult<T> fail(String code, String message) {
            return new TrustedResult<>(false, code, message, null);
        }
    }

    private static final class AtomicBenefitReapplyException extends RuntimeException {
        private final boolean safeToAbort;

        private AtomicBenefitReapplyException(
                String message,
                boolean safeToAbort,
                Throwable cause
        ) {
            super(message, cause);
            this.safeToAbort = safeToAbort;
        }

        private boolean safeToAbort() {
            return safeToAbort;
        }
    }

    private record ShopStockKey(Material material, PotionType potionType) {
    }

    private record ShopDisplayEntry(String stockKey, ItemStack display) {
    }

    private record ShopSelectionStock(Material material, PotionType potionType, int amount) {
    }

    private record PotionStockKey(Material material, PotionType potionType) {
    }

}
