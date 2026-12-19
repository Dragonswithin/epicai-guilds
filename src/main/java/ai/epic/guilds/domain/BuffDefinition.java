package ai.epic.guilds.domain;

import java.time.Duration;

public record BuffDefinition(
        int level,
        BuffType type,
        String key,
        int amplifier,
        double value,
        Duration duration,
        int usesPerDay
) {
    public BuffDefinition {
        if (level < 1) {
            throw new IllegalArgumentException("buff level must be at least 1");
        }
        if (type == null) {
            throw new IllegalArgumentException("buff type cannot be null");
        }
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("buff key cannot be blank");
        }
        duration = duration == null ? Duration.ZERO : duration;
        usesPerDay = Math.max(0, usesPerDay);
    }
}
