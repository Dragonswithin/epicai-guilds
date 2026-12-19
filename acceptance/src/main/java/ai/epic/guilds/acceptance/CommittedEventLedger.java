package ai.epic.guilds.acceptance;

import ai.epic.guilds.api.event.GuildAssignmentTurnInCommittedEvent;
import ai.epic.guilds.api.event.GuildBoostUseCommittedEvent;
import ai.epic.guilds.api.event.GuildKitClaimCommittedEvent;
import ai.epic.guilds.api.event.GuildShopPurchaseCommittedEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Counts EpicAI Guilds' committed events since this boot. A suspended action must publish none,
 * and recovery on a fresh join must not synthesize one, so both show up as a count that moved
 * between two snapshots. The counters live in memory and start at zero on each boot.
 *
 * <p>Bukkit calls the handlers on the server thread; snapshots read there too.
 */
final class CommittedEventLedger implements Listener {
    private int assignment;
    private int kit;
    private int boost;
    private int materialShop;
    private int potionShop;
    private final List<String> operationIds = new ArrayList<>();

    /** The counters as a snapshot field; equal maps mean no committed event between two reads. */
    Map<String, Object> counts() {
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("assignment", assignment);
        counts.put("kit", kit);
        counts.put("boost", boost);
        counts.put("materialShop", materialShop);
        counts.put("potionShop", potionShop);
        counts.put("operationIds", List.copyOf(operationIds));
        return counts;
    }

    void recordAssignment() {
        assignment++;
    }

    void recordKit(UUID operationId) {
        kit++;
        operationIds.add(operationId.toString());
    }

    void recordBoost(UUID operationId) {
        boost++;
        operationIds.add(operationId.toString());
    }

    void recordShop(UUID operationId, boolean potion) {
        if (potion) {
            potionShop++;
        } else {
            materialShop++;
        }
        operationIds.add(operationId.toString());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAssignment(GuildAssignmentTurnInCommittedEvent event) {
        recordAssignment();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onKit(GuildKitClaimCommittedEvent event) {
        recordKit(event.operationId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBoost(GuildBoostUseCommittedEvent event) {
        recordBoost(event.operationId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onShop(GuildShopPurchaseCommittedEvent event) {
        recordShop(event.operationId(), event.potionType() != null);
    }
}
