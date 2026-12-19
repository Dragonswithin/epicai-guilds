package ai.epic.guilds.service;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Converts HELGuilds item markers on items as they turn up, once a HELGuilds import is recorded
 * (migration Phase 4; re-key on sight).
 *
 * <p>Inactive until {@link #activate()} is called, which happens at enable when {@code guilds.db}
 * records an import and right after a successful import; servers that never imported HELGuilds
 * data never touch items. For each item it applies {@link LegacyItemMarkers} to the item meta,
 * to the packed items inside a kit package's serialized contents, and to the preview items inside
 * a kit package bundle, and writes the meta back only when something changed. Contents that fail
 * to deserialize stay as they are and are logged. Inventories are re-keyed slot by slot. Items
 * in shulker boxes held as items, item frames or other entities are converted when they reach an
 * inventory this is asked to re-key. Server thread only.
 */
public final class LegacyItemMarkerRekeyer {
    private final Logger logger;
    private volatile boolean active;

    public LegacyItemMarkerRekeyer(Logger logger) {
        this.logger = logger;
    }

    public void activate() {
        active = true;
    }

    public boolean active() {
        return active;
    }

    /** Re-keys every slot of {@code inventory}; returns the number of items changed. */
    public int rekey(Inventory inventory) {
        if (!active || inventory == null) {
            return 0;
        }
        ItemStack[] contents = inventory.getContents();
        int changed = 0;
        for (int slot = 0; slot < contents.length; slot++) {
            if (rekeyStack(contents[slot])) {
                inventory.setItem(slot, contents[slot]);
                changed++;
            }
        }
        return changed;
    }

    /** Re-keys {@code item} in place; the caller stores it back where its holder needs that. */
    public boolean rekey(ItemStack item) {
        return active && rekeyStack(item);
    }

    private boolean rekeyStack(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return false;
        }
        boolean changed = LegacyItemMarkers.hasLegacyMarkers(meta.getPersistentDataContainer())
                && LegacyItemMarkers.rekey(meta.getPersistentDataContainer(), this::rekeySerialized);
        if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
            List<ItemStack> items = new ArrayList<>(bundle.getItems());
            boolean nested = false;
            for (ItemStack stack : items) {
                nested |= rekeyStack(stack);
            }
            if (nested) {
                bundle.setItems(items);
                changed = true;
            }
        }
        if (changed) {
            item.setItemMeta(meta);
        }
        return changed;
    }

    private byte[] rekeySerialized(byte[] serialized) {
        try {
            ItemStack[] items = ItemStack.deserializeItemsFromBytes(serialized);
            boolean changed = false;
            for (ItemStack stack : items) {
                changed |= rekeyStack(stack);
            }
            return changed ? ItemStack.serializeItemsAsBytes(items) : serialized;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "Could not re-key the contents of a HELGuilds kit package", ex);
            return serialized;
        }
    }
}
