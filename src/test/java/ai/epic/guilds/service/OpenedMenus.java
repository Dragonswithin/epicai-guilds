package ai.epic.guilds.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * The menus of a {@link RunningGuilds}: an inventory of the server's kind that keeps what is put into
 * it, and which one each player has open. A test reads a menu as the names of its items with the
 * lines below them. The items are those of {@code ai.epic.guilds.TextItemStack}.
 */
final class OpenedMenus {
    private final Map<UUID, Inventory> open = new ConcurrentHashMap<>();

    /** An empty inventory, as {@code Bukkit.createInventory} gives one. */
    Inventory create(InventoryHolder holder, int size) {
        ItemStack[] contents = new ItemStack[size];
        return RunningGuilds.proxy(Inventory.class, "Menu", (method, arguments) -> switch (method.getName()) {
            case "getHolder" -> holder;
            case "getSize" -> size;
            case "getContents", "getStorageContents" -> contents.clone();
            case "getItem" -> contents[(Integer) arguments[0]];
            case "setItem" -> contents[(Integer) arguments[0]] = (ItemStack) arguments[1];
            default -> null;
        });
    }

    void open(UUID player, Inventory inventory) {
        open.put(player, inventory);
    }

    void close(UUID player) {
        open.remove(player);
    }

    /** The lines below each named item of the menu that a player has open, in the menu's order; empty without one. */
    Map<String, List<String>> text(UUID player) {
        Map<String, List<String>> items = new LinkedHashMap<>();
        Inventory inventory = open.get(player);
        for (ItemStack item : inventory == null ? new ItemStack[0] : inventory.getContents()) {
            ItemMeta meta = item == null ? null : item.getItemMeta();
            if (meta != null && meta.displayName() != null) {
                List<String> lines = new ArrayList<>();
                for (Component line : meta.lore() == null ? List.<Component>of() : meta.lore()) {
                    lines.add(plain(line));
                }
                items.put(plain(meta.displayName()), lines);
            }
        }
        return items;
    }

    private static String plain(Component text) {
        return PlainTextComponentSerializer.plainText().serialize(text);
    }
}
