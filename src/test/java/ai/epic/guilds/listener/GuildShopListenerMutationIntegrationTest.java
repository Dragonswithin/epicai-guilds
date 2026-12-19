package ai.epic.guilds.listener;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.GuildMenuHolder;
import ai.epic.guilds.service.GuildShopHolder;
import ai.epic.guilds.service.PlayerGuildMenuHolder;
import ai.epic.guilds.storage.GuildRepository;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Shows that clicks in the guild menus and shop reach the atomic entry points of {@code
 * GuildService} (membership, Assignment turn-in, Kits, Boosts, material and potion shop purchases
 * with their exact stock keys) and that duplicate clicks meet the same gate. The service runs over
 * a test economy snapshot of EpicAI-Core's seed catalog.
 */
class GuildShopListenerMutationIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-07-14T18:30:00Z");
    private static final UUID GUI_PLAYER_ID = UUID.fromString("91e8af9d-207c-4f73-a853-44f63610fd10");

    @TempDir
    File tempDir;

    private GuildRepository repository;
    private GuildService service;

    @BeforeEach
    void setUp() {
        repository = new GuildRepository();
        repository.open(tempDir);
        service = new GuildService(
                repository,
                new MessageService(),
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
        service.setCatalog(catalog());
        service.setEconomy(ai.epic.guilds.economy.TestEconomy.seedEconomy());
    }

    @AfterEach
    void tearDown() {
        repository.close();
    }

    @Test
    void confirmLeaveClickRunsTheCommitConfirmedMembershipPath() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        cache(repository.findPlayer(playerId));
        Player player = player(playerId, "Sam");
        PlayerGuildMenuHolder holder = new PlayerGuildMenuHolder("miner");
        holder.setAction(13, PlayerGuildMenuHolder.Action.CONFIRM_LEAVE);
        Inventory top = inventory(holder, Map.of());
        holder.setInventory(top);
        InventoryView view = inventoryView(top, player);
        InventoryClickEvent event = new InventoryClickEvent(
                view,
                InventoryType.SlotType.CONTAINER,
                13,
                ClickType.LEFT,
                InventoryAction.PICKUP_ALL
        );

        new GuildShopListener(service, null).onInventoryClick(event);

        assertThat(event.isCancelled()).isTrue();
        assertThat(repository.findPlayer(playerId).hasGuild()).isFalse();
    }

    @Test
    void paidJoinClickRoutesToTheAtomicMembershipEntryPoint() {
        RecordingAtomicClickDispatcher dispatcher = new RecordingAtomicClickDispatcher();

        InventoryClickEvent event = guildMenuEvent(GuildMenuHolder.Action.APPLY);

        listener(dispatcher).onInventoryClick(event);

        assertThat(event.isCancelled()).isTrue();
        assertThat(dispatcher.calls()).containsExactly(
                AtomicClick.menu(GUI_PLAYER_ID, "miner", GuildMenuHolder.Action.APPLY)
        );
    }

    @Test
    void paidSwitchClickRoutesToTheAtomicMembershipEntryPoint() {
        RecordingAtomicClickDispatcher dispatcher = new RecordingAtomicClickDispatcher();

        InventoryClickEvent event = guildMenuEvent(GuildMenuHolder.Action.SWITCH);

        listener(dispatcher).onInventoryClick(event);

        assertThat(event.isCancelled()).isTrue();
        assertThat(dispatcher.calls()).containsExactly(
                AtomicClick.menu(GUI_PLAYER_ID, "miner", GuildMenuHolder.Action.SWITCH)
        );
    }

    @Test
    void assignmentTurnInClickRoutesToTheAtomicAssignmentEntryPoint() {
        RecordingAtomicClickDispatcher dispatcher = new RecordingAtomicClickDispatcher();

        InventoryClickEvent event = guildMenuEvent(GuildMenuHolder.Action.TURN_IN);

        listener(dispatcher).onInventoryClick(event);

        assertThat(event.isCancelled()).isTrue();
        assertThat(dispatcher.calls()).containsExactly(
                AtomicClick.menu(GUI_PLAYER_ID, "miner", GuildMenuHolder.Action.TURN_IN)
        );
    }

    @Test
    void kitClickRoutesToTheAtomicKitEntryPoint() {
        RecordingAtomicClickDispatcher dispatcher = new RecordingAtomicClickDispatcher();
        PlayerGuildMenuHolder holder = new PlayerGuildMenuHolder("miner");
        holder.setKitId(11, "starter");

        InventoryClickEvent event = event(holder, 11, null);

        listener(dispatcher).onInventoryClick(event);

        assertThat(event.isCancelled()).isTrue();
        assertThat(dispatcher.calls()).containsExactly(AtomicClick.kit(GUI_PLAYER_ID, "miner", "starter"));
    }

    @Test
    void boostClickRoutesToTheAtomicBoostEntryPoint() {
        RecordingAtomicClickDispatcher dispatcher = new RecordingAtomicClickDispatcher();
        PlayerGuildMenuHolder holder = new PlayerGuildMenuHolder("miner");
        holder.setBoostKey(15, "haste");

        InventoryClickEvent event = event(holder, 15, null);

        listener(dispatcher).onInventoryClick(event);

        assertThat(event.isCancelled()).isTrue();
        assertThat(dispatcher.calls()).containsExactly(AtomicClick.boost(GUI_PLAYER_ID, "miner", "haste"));
    }

    @Test
    void materialShopClickRoutesItsExactStockKeyToTheAtomicShopEntryPoint() {
        RecordingAtomicClickDispatcher dispatcher = new RecordingAtomicClickDispatcher();
        GuildShopHolder holder = new GuildShopHolder("miner", 2);
        holder.setStockKey(4, "material:IRON_INGOT");

        InventoryClickEvent event = event(holder, 4, item(Material.IRON_INGOT));

        listener(dispatcher).onInventoryClick(event);

        assertThat(event.isCancelled()).isTrue();
        assertThat(dispatcher.calls()).containsExactly(
                AtomicClick.shop(GUI_PLAYER_ID, "miner", "material:IRON_INGOT", 2)
        );
    }

    @Test
    void potionShopClickRoutesItsExactVariantKeyToTheAtomicShopEntryPoint() {
        RecordingAtomicClickDispatcher dispatcher = new RecordingAtomicClickDispatcher();
        GuildShopHolder holder = new GuildShopHolder("miner", 1);
        holder.setStockKey(6, "potion:POTION:SWIFTNESS");

        InventoryClickEvent event = event(holder, 6, item(Material.POTION));

        listener(dispatcher).onInventoryClick(event);

        assertThat(event.isCancelled()).isTrue();
        assertThat(dispatcher.calls()).containsExactly(
                AtomicClick.shop(GUI_PLAYER_ID, "miner", "potion:POTION:SWIFTNESS", 1)
        );
    }

    @Test
    void duplicateKitClicksBothReachTheSameGateOwnedAtomicEntryPoint() {
        RecordingAtomicClickDispatcher dispatcher = new RecordingAtomicClickDispatcher();
        PlayerGuildMenuHolder holder = new PlayerGuildMenuHolder("miner");
        holder.setKitId(11, "starter");

        listener(dispatcher).onInventoryClick(event(holder, 11, null));
        listener(dispatcher).onInventoryClick(event(holder, 11, null));

        assertThat(dispatcher.calls()).containsExactly(
                AtomicClick.kit(GUI_PLAYER_ID, "miner", "starter"),
                AtomicClick.kit(GUI_PLAYER_ID, "miner", "starter")
        );
    }

    @Test
    void duplicatePaidJoinClicksBothReachTheSameMembershipGateEntryPoint() {
        RecordingAtomicClickDispatcher dispatcher = new RecordingAtomicClickDispatcher();

        listener(dispatcher).onInventoryClick(guildMenuEvent(GuildMenuHolder.Action.APPLY));
        listener(dispatcher).onInventoryClick(guildMenuEvent(GuildMenuHolder.Action.APPLY));

        assertThat(dispatcher.calls()).containsExactly(
                AtomicClick.menu(GUI_PLAYER_ID, "miner", GuildMenuHolder.Action.APPLY),
                AtomicClick.menu(GUI_PLAYER_ID, "miner", GuildMenuHolder.Action.APPLY)
        );
    }

    private GuildShopListener listener(RecordingAtomicClickDispatcher dispatcher) {
        return new GuildShopListener(service, null, dispatcher);
    }

    private InventoryClickEvent guildMenuEvent(GuildMenuHolder.Action action) {
        GuildMenuHolder holder = new GuildMenuHolder("miner");
        holder.setAction(13, action);
        return event(holder, 13, null);
    }

    private InventoryClickEvent event(InventoryHolder holder, int slot, ItemStack currentItem) {
        Map<Integer, ItemStack> items = new HashMap<>();
        if (currentItem != null) {
            items.put(slot, currentItem);
        }
        Inventory top = inventory(holder, items);
        if (holder instanceof GuildMenuHolder guildMenuHolder) {
            guildMenuHolder.setInventory(top);
        } else if (holder instanceof PlayerGuildMenuHolder playerGuildMenuHolder) {
            playerGuildMenuHolder.setInventory(top);
        } else if (holder instanceof GuildShopHolder guildShopHolder) {
            guildShopHolder.setInventory(top);
        }
        Player player = player(GUI_PLAYER_ID, "Sam");
        InventoryView view = inventoryView(top, player);
        return new InventoryClickEvent(
                view,
                InventoryType.SlotType.CONTAINER,
                slot,
                ClickType.LEFT,
                InventoryAction.PICKUP_ALL
        );
    }

    private ItemStack item(Material material) {
        return new TestItemStack(material);
    }

    @SuppressWarnings("unchecked")
    private void cache(PlayerGuildState state) {
        try {
            mapField("stateCache").put(state.playerUuid(), state);
            mapField("assignmentCache").put(state.playerUuid(), List.of());
            mapField("kitCooldownCache").put(state.playerUuid(), Map.of());
            mapField("assignmentStreakCache").put(
                    state.playerUuid(),
                    AssignmentStreak.empty(state.playerUuid(), state.guildId(), NOW)
            );
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("could not seed the authoritative service cache", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, Object> mapField(String name) throws ReflectiveOperationException {
        Field field = GuildService.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(service);
    }

    private Inventory inventory(InventoryHolder holder, Map<Integer, ItemStack> items) {
        return (Inventory) Proxy.newProxyInstance(
                Inventory.class.getClassLoader(),
                new Class<?>[] {Inventory.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getHolder" -> holder;
                    case "getItem" -> items.get((Integer) arguments[0]);
                    case "setItem" -> {
                        ItemStack item = (ItemStack) arguments[1];
                        if (item == null) {
                            items.remove((Integer) arguments[0]);
                        } else {
                            items.put((Integer) arguments[0], item);
                        }
                        yield null;
                    }
                    case "getSize" -> 27;
                    case "getType" -> InventoryType.CHEST;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "PlayerGuildMenuInventory";
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private InventoryView inventoryView(Inventory top, Player player) {
        return (InventoryView) Proxy.newProxyInstance(
                InventoryView.class.getClassLoader(),
                new Class<?>[] {InventoryView.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getTopInventory", "getInventory" -> top;
                    case "getPlayer" -> player;
                    case "convertSlot" -> arguments[0];
                    case "getItem" -> top.getItem((Integer) arguments[0]);
                    case "setItem" -> {
                        top.setItem((Integer) arguments[0], (ItemStack) arguments[1]);
                        yield null;
                    }
                    case "getType" -> InventoryType.CHEST;
                    case "countSlots" -> 27;
                    case "getTitle", "getOriginalTitle" -> "Guild";
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "GuildInventoryView";
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private Player player(UUID playerId, String playerName) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getName" -> playerName;
                    case "isConnected", "isOnline" -> false;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "Player[" + playerName + "]";
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private GuildCatalog catalog() {
        GuildDefinition miner = new GuildDefinition(
                "miner",
                "Mining",
                "Miner",
                Material.DIAMOND_PICKAXE,
                Map.of(1, 0, 2, 100),
                List.of(),
                List.of(),
                List.of(),
                Map.of(),
                java.util.Set.of(),
                java.util.Set.of(),
                List.of(),
                new MannequinDefinition(
                        "Leader",
                        "",
                        "",
                        null,
                        org.bukkit.profile.PlayerTextures.SkinModel.CLASSIC,
                        null,
                        Map.of()
                )
        );
        return new GuildCatalog(
                Map.of("miner", miner),
                1,
                Duration.ofHours(24),
                4.5,
                Duration.ofSeconds(30),
                true,
                true,
                Duration.ofSeconds(5),
                List.of(2),
                5,
                0.5,
                Material.DIAMOND
        );
    }

    private enum AtomicRoute {
        GUILD_MENU,
        KIT,
        BOOST,
        SHOP
    }

    private record AtomicClick(
            AtomicRoute route,
            UUID playerId,
            String guildId,
            String value,
            GuildMenuHolder.Action menuAction,
            int page
    ) {
        private static AtomicClick menu(UUID playerId, String guildId, GuildMenuHolder.Action action) {
            return new AtomicClick(AtomicRoute.GUILD_MENU, playerId, guildId, null, action, 0);
        }

        private static AtomicClick kit(UUID playerId, String guildId, String kitId) {
            return new AtomicClick(AtomicRoute.KIT, playerId, guildId, kitId, null, 0);
        }

        private static AtomicClick boost(UUID playerId, String guildId, String boostKey) {
            return new AtomicClick(AtomicRoute.BOOST, playerId, guildId, boostKey, null, 0);
        }

        private static AtomicClick shop(UUID playerId, String guildId, String stockKey, int page) {
            return new AtomicClick(AtomicRoute.SHOP, playerId, guildId, stockKey, null, page);
        }
    }

    private static final class RecordingAtomicClickDispatcher
            implements GuildShopListener.AtomicClickDispatcher {
        private final List<AtomicClick> calls = new ArrayList<>();

        @Override
        public void handleGuildMenuAction(Player player, String guildId, GuildMenuHolder.Action action) {
            calls.add(AtomicClick.menu(player.getUniqueId(), guildId, action));
        }

        @Override
        public void claimKitFromMenu(Player player, String guildId, String kitId) {
            calls.add(AtomicClick.kit(player.getUniqueId(), guildId, kitId));
        }

        @Override
        public void activateBoostFromMenu(Player player, String guildId, String boostKey) {
            calls.add(AtomicClick.boost(player.getUniqueId(), guildId, boostKey));
        }

        @Override
        public void buyShopItem(Player player, String guildId, String stockKey, int page) {
            calls.add(AtomicClick.shop(player.getUniqueId(), guildId, stockKey, page));
        }

        private List<AtomicClick> calls() {
            return List.copyOf(calls);
        }
    }

    private static final class TestItemStack extends ItemStack {
        private final Material material;

        private TestItemStack(Material material) {
            this.material = material;
        }

        @Override
        public Material getType() {
            return material;
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0F;
        }
        if (type == double.class) {
            return 0D;
        }
        return null;
    }
}
