package ai.epic.guilds.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class KitCooldownTest {
    @Test
    void kitIsReadyOnlyAfterCooldownExpires() {
        Instant now = Instant.parse("2026-05-04T12:00:00Z");
        Instant claimed = now.minus(Duration.ofHours(23));

        assertThat(KitCooldown.ready(claimed, Duration.ofHours(24), now)).isFalse();
        assertThat(KitCooldown.remaining(claimed, Duration.ofHours(24), now)).isEqualTo(Duration.ofHours(1));
        assertThat(KitCooldown.ready(claimed.minus(Duration.ofHours(1)), Duration.ofHours(24), now)).isTrue();
    }
}
