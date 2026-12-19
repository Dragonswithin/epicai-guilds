package ai.epic.guilds.acceptance;

import ai.epic.guilds.acceptance.PlayerSample.Effect;
import ai.epic.guilds.acceptance.PlayerSample.Inventory;
import ai.epic.guilds.acceptance.PlayerSample.OpenMenu;
import ai.epic.guilds.api.EpicAiGuildsApi;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;

/**
 * Samples one online player's Bukkit-owned state on the server thread: the {@link PlayerProbe}
 * used on a live server. Serializes inventories through Paper, so it runs only on a live server;
 * the local tests cover the logic around it with a fake probe, and its own reads are first proved
 * by the integration matrix.
 */
final class BukkitPlayerProbe implements PlayerProbe {
    private final EpicAiGuildsApi api;

    BukkitPlayerProbe(EpicAiGuildsApi api) {
        this.api = Objects.requireNonNull(api, "api");
    }

    @Override
    public int onlineCount() {
        return Bukkit.getOnlinePlayers().size();
    }

    @Override
    public PlayerSample sample(UUID playerUuid) {
        Player player = Bukkit.getPlayer(playerUuid);
        if (player == null || !player.isOnline()) {
            return null;
        }
        return new PlayerSample(
                System.identityHashCode(player),
                player.getName(),
                PlayerDataMarkers.read(player.getPersistentDataContainer()),
                inventory(player),
                effects(player),
                openMenu(player),
                api.cachedMember(player).orElse(null)
        );
    }

    private static Inventory inventory(Player player) {
        ItemStack[] storage = player.getInventory().getStorageContents();
        ItemStack[] full = player.getInventory().getContents();
        List<String> nonempty = new ArrayList<>();
        Map<String, Integer> counts = new TreeMap<>();
        for (int slot = 0; slot < full.length; slot++) {
            ItemStack stack = full[slot];
            if (!empty(stack)) {
                nonempty.add(slot + "=" + stack.getType().name() + "x" + stack.getAmount());
                counts.merge(stack.getType().name(), stack.getAmount(), Integer::sum);
            }
        }
        ItemStack cursor = player.getItemOnCursor();
        String cursorEvidence = empty(cursor)
                ? "empty"
                : cursor.getType().name() + "x" + cursor.getAmount()
                        + "/" + sha256(ItemStack.serializeItemsAsBytes(new ItemStack[] {cursor}));
        return new Inventory(
                player.getInventory().getHeldItemSlot(),
                sha256(ItemStack.serializeItemsAsBytes(storage)),
                sha256(ItemStack.serializeItemsAsBytes(full)),
                cursorEvidence,
                nonempty,
                counts
        );
    }

    private static List<Effect> effects(Player player) {
        List<PotionEffect> active = new ArrayList<>(player.getActivePotionEffects());
        active.sort(Comparator.comparing(effect -> effect.getType().getKey().toString()));
        List<Effect> effects = new ArrayList<>(active.size());
        for (PotionEffect effect : active) {
            effects.add(new Effect(
                    effect.getType().getKey().toString(),
                    effect.getAmplifier(),
                    effect.getDuration(),
                    effect.isAmbient()
            ));
        }
        return effects;
    }

    /** Null when only the player's own inventory is open, which is every non-menu state. */
    private static OpenMenu openMenu(Player player) {
        InventoryView view = player.getOpenInventory();
        if (view.getType() == InventoryType.CRAFTING) {
            return null;
        }
        InventoryHolder holder = view.getTopInventory().getHolder(false);
        return new OpenMenu(
                holder == null ? "none" : holder.getClass().getSimpleName(),
                PlainTextComponentSerializer.plainText().serialize(view.title())
        );
    }

    private static boolean empty(ItemStack stack) {
        return stack == null || stack.getAmount() <= 0 || stack.getType().isAir();
    }

    private static String sha256(byte[] payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
