package ai.epic.guilds.domain;

import java.time.Duration;
import java.time.Instant;

public final class KitCooldown {
    private KitCooldown() {
    }

    public static boolean ready(Instant lastClaimedAt, Duration cooldown, Instant now) {
        if (lastClaimedAt == null || cooldown.isZero() || cooldown.isNegative()) {
            return true;
        }
        return !now.isBefore(lastClaimedAt.plus(cooldown));
    }

    public static Duration remaining(Instant lastClaimedAt, Duration cooldown, Instant now) {
        if (ready(lastClaimedAt, cooldown, now)) {
            return Duration.ZERO;
        }
        return Duration.between(now, lastClaimedAt.plus(cooldown));
    }
}
