package ai.epic.guilds.service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Moves HELGuilds item markers from the {@code helguilds:} namespace to {@code epicai-guilds:}
 * in one item's persistent data, so the plugin reads a single namespace after a HELGuilds import.
 *
 * <p>{@link #MARKERS} lists every item marker HELGuilds {@code 449dce2} wrote (kit item, kit
 * package and preview markers from {@code GuildService}, and the chef food marker from
 * {@code TaskProgressListener}) with the type both plugins store. A legacy marker is copied under
 * the new key unless the item already has that key, and then removed; a legacy marker holding an
 * unexpected type, or one not in the list, is left alone. A kit package's serialized contents
 * pass through the caller's transform so the packed items are re-keyed too. Entity tags such as
 * the old leader markers are not item data and are not touched. Callers run on the server thread
 * with a mutable container from an item meta; see {@link LegacyItemMarkerRekeyer}.
 */
public final class LegacyItemMarkers {
    public static final String LEGACY_NAMESPACE = "helguilds";
    public static final String NAMESPACE = "epicai-guilds";
    static final String PACKAGE_CONTENTS = "kit_package_contents";
    static final Map<String, PersistentDataType<?, ?>> MARKERS = markers();

    private LegacyItemMarkers() {
    }

    public static boolean hasLegacyMarkers(PersistentDataContainer data) {
        return data.getKeys().stream()
                .anyMatch(key -> LEGACY_NAMESPACE.equals(key.getNamespace()) && MARKERS.containsKey(key.getKey()));
    }

    /**
     * Re-keys every known legacy marker in {@code data}; {@code packageContents} maps a kit
     * package's serialized contents to their re-keyed form. Returns whether {@code data} changed.
     */
    public static boolean rekey(PersistentDataContainer data, UnaryOperator<byte[]> packageContents) {
        boolean changed = false;
        for (Map.Entry<String, PersistentDataType<?, ?>> marker : MARKERS.entrySet()) {
            changed |= move(data, marker.getKey(), marker.getValue(), packageContents);
        }
        return changed;
    }

    private static <P, C> boolean move(
            PersistentDataContainer data,
            String name,
            PersistentDataType<P, C> type,
            UnaryOperator<byte[]> packageContents
    ) {
        NamespacedKey legacy = new NamespacedKey(LEGACY_NAMESPACE, name);
        if (!data.has(legacy, type)) {
            return false;
        }
        NamespacedKey current = new NamespacedKey(NAMESPACE, name);
        if (!data.has(current)) {
            C value = data.get(legacy, type);
            if (PACKAGE_CONTENTS.equals(name) && value instanceof byte[] contents) {
                value = type.getComplexType().cast(packageContents.apply(contents));
            }
            data.set(current, type, value);
        }
        data.remove(legacy);
        return true;
    }

    private static Map<String, PersistentDataType<?, ?>> markers() {
        Map<String, PersistentDataType<?, ?>> markers = new LinkedHashMap<>();
        markers.put("kit_item", PersistentDataType.BYTE);
        markers.put("kit_item_owner", PersistentDataType.STRING);
        markers.put("kit_item_name", PersistentDataType.STRING);
        markers.put("kit_package", PersistentDataType.BYTE);
        markers.put(PACKAGE_CONTENTS, PersistentDataType.BYTE_ARRAY);
        markers.put("kit_package_guild", PersistentDataType.STRING);
        markers.put("kit_package_kit", PersistentDataType.STRING);
        markers.put("kit_package_preview_item", PersistentDataType.BYTE);
        markers.put("kit_package_preview_owner", PersistentDataType.STRING);
        markers.put("kit_package_preview_package", PersistentDataType.STRING);
        markers.put("chef_food_effect", PersistentDataType.STRING);
        return Collections.unmodifiableMap(markers);
    }
}
