package ai.epic.guilds.domain;

import java.time.Duration;
import java.util.List;

public record KitDefinition(
        String id,
        String name,
        int requiredLevel,
        Duration cooldown,
        List<KitItemDefinition> items
) {
    public KitDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("kit id cannot be blank");
        }
        if (requiredLevel < 1) {
            throw new IllegalArgumentException("kit level must be at least 1");
        }
        items = List.copyOf(items);
    }
}
