package ai.epic.guilds.acceptance;

import ai.epic.guilds.acceptance.PlayerDataMarkers.Marker;
import ai.epic.guilds.api.GuildMemberSnapshot;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What one server tick can see of a player outside SQLite: recovery markers, inventory, effects,
 * the open menu and the cached member. {@link #stableKey} is the part that must not move across a
 * snapshot; an effect's remaining duration counts down on its own, so it is reported but left out.
 *
 * @param session identifies this connection, so a rejoin during a snapshot is seen
 * @param name the online player's name
 * @param markers the four recovery markers by key name
 * @param inventory exact inventory evidence
 * @param effects active potion effects, sorted by type
 * @param openMenu the open custom menu, or null
 * @param cachedMember EpicAI Guilds' cached member, or null when it has none
 */
record PlayerSample(
        int session,
        String name,
        Map<String, Marker> markers,
        Inventory inventory,
        List<Effect> effects,
        OpenMenu openMenu,
        GuildMemberSnapshot cachedMember
) {
    /**
     * Inventory evidence.
     *
     * @param heldSlot the selected hotbar slot
     * @param storageSha256 digest of the exact serialized storage contents
     * @param fullSha256 digest of the exact serialized full contents
     * @param cursor {@code empty}, or the cursor stack's material, amount and digest
     * @param nonempty {@code slot=MATERIALxAMOUNT} per occupied slot
     * @param counts total amount per material across the full contents
     */
    record Inventory(
            int heldSlot,
            String storageSha256,
            String fullSha256,
            String cursor,
            List<String> nonempty,
            Map<String, Integer> counts
    ) {
        Map<String, Object> toJson() {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("heldSlot", heldSlot);
            json.put("storageSha256", storageSha256);
            json.put("fullSha256", fullSha256);
            json.put("cursor", cursor);
            json.put("nonempty", nonempty);
            json.put("counts", counts);
            return json;
        }
    }

    /** One active potion effect. */
    record Effect(String type, int amplifier, int durationTicks, boolean ambient) {
        Map<String, Object> toJson() {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("type", type);
            json.put("amplifier", amplifier);
            json.put("durationTicks", durationTicks);
            json.put("ambient", ambient);
            return json;
        }
    }

    /** The open custom menu: its holder's class name and plain title. */
    record OpenMenu(String holder, String title) {
        Map<String, Object> toJson() {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("holder", holder);
            json.put("title", title);
            return json;
        }
    }

    String stableKey() {
        StringBuilder key = new StringBuilder();
        key.append(session).append('|').append(markers).append('|')
                .append(inventory.heldSlot()).append('|')
                .append(inventory.storageSha256()).append('|')
                .append(inventory.fullSha256()).append('|')
                .append(inventory.cursor()).append('|')
                .append(openMenu).append('|')
                .append(cachedMember);
        for (Effect effect : effects) {
            key.append('|').append(effect.type()).append(':').append(effect.amplifier());
        }
        return key.toString();
    }

    Map<String, Object> markersJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        markers.forEach((name, marker) -> json.put(name, marker.toJson()));
        return json;
    }

    List<Map<String, Object>> effectsJson() {
        return effects.stream().map(Effect::toJson).toList();
    }
}
