package ai.epic.guilds.service;

import ai.epic.guilds.domain.TaskType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionType;

/**
 * Retains task progress observed while an Assignment turn-in owns the shared
 * player mutation gate. Buffered events are replayed only after authoritative
 * Assignment state has been committed or reloaded.
 */
final class AssignmentProgressBuffer {
    private final Set<UUID> activePlayers = new HashSet<>();
    private final Map<UUID, List<Progress>> pending = new HashMap<>();

    synchronized void begin(UUID playerUuid) {
        if (!activePlayers.add(playerUuid)) {
            throw new IllegalStateException("assignment progress buffering is already active");
        }
    }

    synchronized boolean bufferIfActive(UUID playerUuid, Progress progress) {
        if (!activePlayers.contains(playerUuid)) {
            return false;
        }
        buffer(playerUuid, progress);
        return true;
    }

    /** Retains progress for a gate owner that predates progress buffering. */
    synchronized void buffer(UUID playerUuid, Progress progress) {
        pending.computeIfAbsent(
                Objects.requireNonNull(playerUuid, "playerUuid"),
                ignored -> new ArrayList<>()
        ).add(Objects.requireNonNull(progress, "progress"));
    }

    synchronized void end(UUID playerUuid) {
        activePlayers.remove(playerUuid);
    }

    synchronized List<Progress> drain(UUID playerUuid) {
        List<Progress> progress = pending.remove(playerUuid);
        return progress == null ? List.of() : List.copyOf(progress);
    }

    synchronized boolean hasPending(UUID playerUuid) {
        return pending.containsKey(playerUuid);
    }

    record Progress(
            TaskType type,
            Material material,
            EntityType entityType,
            String biome,
            Set<String> enchantments,
            PotionType potionType,
            int amount
    ) {
        Progress {
            enchantments = enchantments == null ? Set.of() : Set.copyOf(enchantments);
        }
    }
}
