package ai.epic.guilds.acceptance;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Reads EpicAI Guilds' four player-data recovery markers as evidence. The formats are decoded here
 * independently of the production journals on purpose: what recovery wrote is checked against the
 * documented format, so a production format change fails this harness rather than matching it.
 *
 * <p>Markers: {@code paid_membership_operation} (one UUID string),
 * {@code assignment_turnin_operations} ({@code v1:} plus sorted comma-separated UUIDs),
 * {@code atomic_benefit_sequence} (a positive long watermark that stays after settlement) and
 * {@code kit_package_unpack_journal} (int version 1 then the UUID's two longs). Decoding never
 * throws: a bad value is reported {@code malformed}, which fails acceptance.
 */
final class PlayerDataMarkers {
    static final String NAMESPACE = "epicai-guilds";
    static final String PAID = "paid_membership_operation";
    static final String ASSIGNMENT = "assignment_turnin_operations";
    static final String BENEFIT = "atomic_benefit_sequence";
    static final String KIT_PACKAGE = "kit_package_unpack_journal";
    private static final int KIT_MARKER_VERSION = 1;
    private static final int KIT_MARKER_BYTES = Integer.BYTES + (Long.BYTES * 2);
    private static final int MAX_ASSIGNMENT_OPERATIONS = 256;

    private PlayerDataMarkers() {
    }

    /**
     * One marker's evidence.
     *
     * @param state {@code absent}, {@code present} or {@code malformed}
     * @param operations the operation IDs it names, sorted as stored
     * @param watermark the Atomic-benefit watermark, or null
     */
    record Marker(String state, List<String> operations, Long watermark) {
        static final Marker ABSENT = new Marker("absent", List.of(), null);
        static final Marker MALFORMED = new Marker("malformed", List.of(), null);

        static Marker ofOperations(List<String> operations) {
            return new Marker("present", List.copyOf(operations), null);
        }

        Map<String, Object> toJson() {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("state", state);
            json.put("operations", operations);
            json.put("watermark", watermark);
            return json;
        }
    }

    static Map<String, Marker> read(PersistentDataContainer data) {
        Map<String, Marker> markers = new LinkedHashMap<>();
        markers.put(PAID, readPaid(data));
        markers.put(ASSIGNMENT, readAssignment(data));
        markers.put(BENEFIT, readBenefit(data));
        markers.put(KIT_PACKAGE, readKitPackage(data));
        return markers;
    }

    private static NamespacedKey key(String name) {
        return new NamespacedKey(NAMESPACE, name);
    }

    private static Marker readPaid(PersistentDataContainer data) {
        NamespacedKey key = key(PAID);
        if (!data.has(key)) {
            return Marker.ABSENT;
        }
        if (!data.has(key, PersistentDataType.STRING)) {
            return Marker.MALFORMED;
        }
        return decodePaid(data.get(key, PersistentDataType.STRING));
    }

    private static Marker readAssignment(PersistentDataContainer data) {
        NamespacedKey key = key(ASSIGNMENT);
        if (!data.has(key)) {
            return Marker.ABSENT;
        }
        if (!data.has(key, PersistentDataType.STRING)) {
            return Marker.MALFORMED;
        }
        return decodeAssignment(data.get(key, PersistentDataType.STRING));
    }

    private static Marker readBenefit(PersistentDataContainer data) {
        NamespacedKey key = key(BENEFIT);
        if (!data.has(key)) {
            return Marker.ABSENT;
        }
        if (!data.has(key, PersistentDataType.LONG)) {
            return Marker.MALFORMED;
        }
        return decodeBenefit(data.get(key, PersistentDataType.LONG));
    }

    private static Marker readKitPackage(PersistentDataContainer data) {
        NamespacedKey key = key(KIT_PACKAGE);
        if (!data.has(key)) {
            return Marker.ABSENT;
        }
        if (!data.has(key, PersistentDataType.BYTE_ARRAY)) {
            return Marker.MALFORMED;
        }
        return decodeKitPackage(data.get(key, PersistentDataType.BYTE_ARRAY));
    }

    static Marker decodePaid(String value) {
        if (value == null) {
            return Marker.MALFORMED;
        }
        UUID operation = canonicalUuid(value);
        return operation == null ? Marker.MALFORMED : Marker.ofOperations(List.of(operation.toString()));
    }

    static Marker decodeAssignment(String value) {
        String prefix = "v1:";
        if (value == null || !value.startsWith(prefix)) {
            return Marker.MALFORMED;
        }
        String payload = value.substring(prefix.length());
        if (payload.isEmpty()) {
            return Marker.ABSENT;
        }
        String[] parts = payload.split(",", -1);
        if (parts.length > MAX_ASSIGNMENT_OPERATIONS) {
            return Marker.MALFORMED;
        }
        List<UUID> operations = new ArrayList<>(parts.length);
        Set<UUID> unique = new HashSet<>();
        for (String part : parts) {
            UUID operation = canonicalUuid(part);
            if (operation == null || !unique.add(operation)) {
                return Marker.MALFORMED;
            }
            operations.add(operation);
        }
        if (!operations.equals(operations.stream().sorted().toList())) {
            return Marker.MALFORMED;
        }
        return Marker.ofOperations(operations.stream().map(UUID::toString).toList());
    }

    static Marker decodeBenefit(Long value) {
        if (value == null || value <= 0L) {
            return Marker.MALFORMED;
        }
        return new Marker("present", List.of(), value);
    }

    static Marker decodeKitPackage(byte[] value) {
        if (value == null || value.length != KIT_MARKER_BYTES) {
            return Marker.MALFORMED;
        }
        ByteBuffer buffer = ByteBuffer.wrap(value);
        if (buffer.getInt() != KIT_MARKER_VERSION) {
            return Marker.MALFORMED;
        }
        return Marker.ofOperations(List.of(new UUID(buffer.getLong(), buffer.getLong()).toString()));
    }

    private static UUID canonicalUuid(String value) {
        try {
            UUID parsed = UUID.fromString(value);
            return parsed.toString().equalsIgnoreCase(value) ? parsed : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
