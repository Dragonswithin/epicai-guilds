package ai.epic.guilds.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Covers {@link GuildRules}: what using a guildmaster means, and when a new Assignment set is due. */
class GuildRulesTest {
    @Test
    void enforcesOneGuildAtATimeDecision() {
        assertThat(GuildRules.joinDecision(null, "miner")).isEqualTo(GuildRules.JoinDecision.JOIN_NEW);
        assertThat(GuildRules.joinDecision("miner", "miner")).isEqualTo(GuildRules.JoinDecision.SAME_GUILD);
        assertThat(GuildRules.joinDecision("miner", "farmer")).isEqualTo(GuildRules.JoinDecision.OTHER_GUILD);
    }

    @Test
    void aNewAssignmentSetIsDueWithoutOneOrWhenEveryAssignmentHasExpired() {
        Instant now = Instant.parse("2026-07-14T19:00:00Z");
        ActiveAssignment current = AssignmentStatusTest.assignment(4, now.plusSeconds(1), true);
        ActiveAssignment expired = AssignmentStatusTest.assignment(0, now, false);

        assertThat(GuildRules.needsNewAssignments(List.of(), now)).isTrue();
        assertThat(GuildRules.needsNewAssignments(List.of(expired, expired), now)).isTrue();
        assertThat(GuildRules.needsNewAssignments(List.of(expired, current), now)).isFalse();
        assertThat(GuildRules.needsNewAssignments(List.of(current), now)).as("turned in, but not over").isFalse();
    }
}
