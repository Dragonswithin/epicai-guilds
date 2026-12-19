package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.core.api.ApiVersion;
import ai.epic.core.api.capability.ActorCapability;
import ai.epic.guilds.api.GuildLeaderSnapshot;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Covers Guilds' startup check of EpicAI-Core (leaders and economy) and the owner key it gives each leader. */
class GuildsCoreContractTest {
    private static final Set<ActorCapability> ALL = EnumSet.allOf(ActorCapability.class);

    @Test
    void acceptsTheVerifiedApiAndLaterMinorsOfTheSameMajor() {
        assertThat(GuildsCoreContract.validationFailure(GuildsCoreContract.REQUIRED_API, ALL)).isNull();
        assertThat(GuildsCoreContract.validationFailure(
                new ApiVersion(GuildsCoreContract.REQUIRED_API.major(), GuildsCoreContract.REQUIRED_API.minor() + 1),
                ALL)).isNull();
    }

    @Test
    void refusesAnOlderMinorAnotherMajorOrNoVersion() {
        assertThat(GuildsCoreContract.validationFailure(new ApiVersion(3, 24), ALL)).contains("requires EpicAI-Core API 3.25");
        assertThat(GuildsCoreContract.validationFailure(new ApiVersion(4, 0), ALL)).isNotNull();
        assertThat(GuildsCoreContract.validationFailure(null, ALL)).isNotNull();
    }

    @Test
    void refusesAPlatformWithoutNavigationOrLook() {
        assertThat(GuildsCoreContract.validationFailure(
                GuildsCoreContract.REQUIRED_API, EnumSet.of(ActorCapability.LOOK)))
                .contains("LOCAL_NAVIGATION");
        assertThat(GuildsCoreContract.validationFailure(GuildsCoreContract.REQUIRED_API, null))
                .contains("LOOK");
    }

    @Test
    void ownerKeyMatchesThePublicSnapshotKey() {
        assertThat(GuildsCoreContract.ownerKey(42L).toString())
                .isEqualTo("epicai-guilds:guild-leader/42")
                .isEqualTo(GuildLeaderSnapshot.runtimeOwnerKey(42L));
        assertThat(GuildsCoreContract.ownerKey(42L).namespace()).isEqualTo(GuildsCoreContract.PLUGIN_KEY.value());
    }
}
