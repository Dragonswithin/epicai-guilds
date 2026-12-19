package ai.epic.guilds.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class GuildRulesTest {
    @Test
    void enforcesOneGuildAtATimeDecision() {
        assertThat(GuildRules.joinDecision(null, "miner")).isEqualTo(GuildRules.JoinDecision.JOIN_NEW);
        assertThat(GuildRules.joinDecision("miner", "miner")).isEqualTo(GuildRules.JoinDecision.SAME_GUILD);
        assertThat(GuildRules.joinDecision("miner", "farmer")).isEqualTo(GuildRules.JoinDecision.OTHER_GUILD);
    }
}
