package ai.epic.guilds;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EpicAiGuildsFeaturesTest {
    @Test
    void guildWorksRemainDisabledUntilBuildingSystemIsComplete() {
        assertThat(EpicAiGuildsFeatures.GUILD_WORKS_ENABLED).isFalse();
        assertThat(EpicAiGuildsFeatures.GUILD_WORKS_DISABLED_MESSAGE).contains("temporarily disabled");
    }
}
