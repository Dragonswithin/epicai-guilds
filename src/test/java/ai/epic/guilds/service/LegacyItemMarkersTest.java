package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

/**
 * Re-keying of HELGuilds item markers by {@link LegacyItemMarkers}, against an in-memory
 * {@link PersistentDataContainer} that checks stored types the way Paper's container does.
 */
class LegacyItemMarkersTest {
    private static final byte[] PACKED = "packed".getBytes(StandardCharsets.UTF_8);
    private static final byte[] REPACKED = "repacked".getBytes(StandardCharsets.UTF_8);

    @Test
    void movesEveryKnownMarkerAndRekeysPackageContents() {
        Map<NamespacedKey, Object> stored = new LinkedHashMap<>();
        PersistentDataContainer data = container(stored);
        for (Map.Entry<String, PersistentDataType<?, ?>> marker : LegacyItemMarkers.MARKERS.entrySet()) {
            stored.put(legacy(marker.getKey()), sample(marker.getValue()));
        }

        assertThat(LegacyItemMarkers.hasLegacyMarkers(data)).isTrue();
        assertThat(LegacyItemMarkers.rekey(data, contents -> REPACKED)).isTrue();

        assertThat(stored.keySet()).allMatch(key -> LegacyItemMarkers.NAMESPACE.equals(key.getNamespace()));
        assertThat(stored).hasSize(LegacyItemMarkers.MARKERS.size());
        assertThat(stored.get(current("kit_item"))).isEqualTo((byte) 1);
        assertThat(stored.get(current("chef_food_effect"))).isEqualTo("value");
        assertThat((byte[]) stored.get(current(LegacyItemMarkers.PACKAGE_CONTENTS))).isEqualTo(REPACKED);
        assertThat(LegacyItemMarkers.hasLegacyMarkers(data)).isFalse();
    }

    @Test
    void keepsAnExistingCurrentValueAndDropsTheLegacyOne() {
        Map<NamespacedKey, Object> stored = new LinkedHashMap<>();
        stored.put(legacy("kit_item_owner"), "old-owner");
        stored.put(current("kit_item_owner"), "new-owner");

        assertThat(LegacyItemMarkers.rekey(container(stored), UnaryOperator.identity())).isTrue();

        assertThat(stored).containsExactly(Map.entry(current("kit_item_owner"), "new-owner"));
    }

    @Test
    void leavesUnknownAndMistypedLegacyKeysAlone() {
        Map<NamespacedKey, Object> stored = new LinkedHashMap<>();
        stored.put(legacy("leader_id"), "7");
        stored.put(legacy("kit_item"), "not-a-byte");
        AtomicInteger transforms = new AtomicInteger();

        boolean changed = LegacyItemMarkers.rekey(container(stored), contents -> {
            transforms.incrementAndGet();
            return contents;
        });

        assertThat(changed).isFalse();
        assertThat(transforms).hasValue(0);
        assertThat(stored).containsOnlyKeys(legacy("leader_id"), legacy("kit_item"));
    }

    @Test
    void currentItemsAreNotLegacy() {
        Map<NamespacedKey, Object> stored = new LinkedHashMap<>();
        stored.put(current("kit_package"), (byte) 1);
        stored.put(current(LegacyItemMarkers.PACKAGE_CONTENTS), PACKED);

        assertThat(LegacyItemMarkers.hasLegacyMarkers(container(stored))).isFalse();
        assertThat(LegacyItemMarkers.rekey(container(stored), contents -> REPACKED)).isFalse();
        assertThat((byte[]) stored.get(current(LegacyItemMarkers.PACKAGE_CONTENTS))).isEqualTo(PACKED);
    }

    private static Object sample(PersistentDataType<?, ?> type) {
        if (type.getPrimitiveType() == Byte.class) {
            return (byte) 1;
        }
        if (type.getPrimitiveType() == byte[].class) {
            return PACKED;
        }
        return "value";
    }

    private static NamespacedKey legacy(String name) {
        return new NamespacedKey(LegacyItemMarkers.LEGACY_NAMESPACE, name);
    }

    private static NamespacedKey current(String name) {
        return new NamespacedKey(LegacyItemMarkers.NAMESPACE, name);
    }

    private static PersistentDataContainer container(Map<NamespacedKey, Object> stored) {
        return (PersistentDataContainer) Proxy.newProxyInstance(
                LegacyItemMarkersTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKeys" -> java.util.Set.copyOf(stored.keySet());
                    case "has" -> args.length == 1
                            ? stored.containsKey(args[0])
                            : matches(stored.get(args[0]), (PersistentDataType<?, ?>) args[1]);
                    case "get" -> matches(stored.get(args[0]), (PersistentDataType<?, ?>) args[1])
                            ? stored.get(args[0])
                            : null;
                    case "set" -> {
                        stored.put((NamespacedKey) args[0], args[2]);
                        yield null;
                    }
                    case "remove" -> {
                        stored.remove(args[0]);
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static boolean matches(Object value, PersistentDataType<?, ?> type) {
        return value != null && type.getPrimitiveType().isInstance(value);
    }
}
